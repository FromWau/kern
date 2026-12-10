package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.host.Errno
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.milliseconds

class SharedInotifyTest {
    private val kernel = FakeInotifyCalls(existing = setOf("/w", "/w/x", "/w/y", "/w/z"))
    private val inotify = SharedInotify(kernel)

    private fun watch(folders: Map<String, Set<String>>): FolderWaker =
        assertIs<FolderWaker>(inotify.subscribe(folders.mapKeys { Path(it.key) }))

    @Test
    fun `a watch two watchers share stays until the last of them closes`() = runBlocking {
        val first = watch(mapOf("/w/x" to setOf("a")))
        val second = watch(mapOf("/w/x" to setOf("a")))
        val wd = kernel.wdOf("/w/x")

        first.close()
        kernel.deliver(InotifyRecord(wd, InotifyEvent.MODIFY.bit, "a"))

        assertEquals(Wake.Changed, second.nextNews())
        second.close()
        assertEquals(emptySet(), kernel.watched())
        assertEquals(emptySet(), kernel.openFds())
    }

    @Test
    fun `an overflow reaches every watcher`() = runBlocking {
        val first = watch(mapOf("/w/x" to setOf("a")))
        val second = watch(mapOf("/w/y" to setOf("a")))

        kernel.deliver(InotifyRecord(-1, InotifyEvent.Q_OVERFLOW.bit, null))

        assertEquals(Wake.Overflow, first.nextNews())
        assertEquals(Wake.Overflow, second.nextNews())
        first.close()
        second.close()
    }

    @Test
    fun `an event on a shared watch that a watcher did not ask for is not its news`() = runBlocking {
        val folder = watch(mapOf("/w/x" to setOf("a")))
        // Watches /w/x as its file, with fewer events than a folder watch asks for.
        val file = watch(mapOf("/w" to setOf("x")))

        kernel.deliver(InotifyRecord(kernel.wdOf("/w/x"), InotifyEvent.DELETE_SELF.bit, null))

        assertEquals(Wake.FolderGone, folder.nextNews())
        assertEquals(Wake.Quiet, file.next(WatchWaits))
        folder.close()
        file.close()
    }

    @Test
    fun `events of a removed watch are no news to the watch given its number again`() = runBlocking {
        val keeper = watch(mapOf("/w/z" to setOf("a")))
        val removed = watch(mapOf("/w/x" to setOf("a")))
        val wd = kernel.wdOf("/w/x")
        kernel.queue(InotifyRecord(wd, InotifyEvent.MODIFY.bit, "a"))
        removed.close()

        val reused = watch(mapOf("/w/y" to setOf("a")))
        assertEquals(wd, kernel.wdOf("/w/y"))
        kernel.deliver()

        assertEquals(Wake.Quiet, reused.next(WatchWaits))
        kernel.deliver(InotifyRecord(wd, InotifyEvent.CREATE.bit, "a"))
        assertEquals(Wake.Changed, reused.nextNews())
        keeper.close()
        reused.close()
    }

    @Test
    fun `a missing folder after one watched leaves only the watches of the other watchers`() {
        val keeper = watch(mapOf("/w/z" to setOf("a")))

        val watch = inotify.subscribe(mapOf(Path("/w/x") to setOf("a"), Path("/w/missing") to setOf("a")))

        assertEquals(FolderWatch.Missing, watch)
        assertEquals(setOf("/w/z"), kernel.watched())
        keeper.close()
    }

    @Test
    fun `a folder past the watch limit is Refused and leaves no watch behind`() {
        val kernel = FakeInotifyCalls(existing = setOf("/w/x", "/w/y"), watchLimit = 1)

        val watch = SharedInotify(kernel).subscribe(mapOf(Path("/w/x") to setOf("a"), Path("/w/y") to setOf("a")))

        assertEquals(FolderWatch.Refused("inotify_add_watch /w/y errno 28 (ENOSPC)"), watch)
        assertEquals(emptySet(), kernel.watched())
    }

    @Test
    fun `a folder the system will not watch is Refused with its errno and leaves no watch behind`() {
        val kernel = FakeInotifyCalls(existing = setOf("/w/x", "/w/y"), forbidden = setOf("/w/y"))

        val watch = SharedInotify(kernel).subscribe(mapOf(Path("/w/x") to setOf("a"), Path("/w/y") to setOf("a")))

        assertEquals(FolderWatch.Refused("inotify_add_watch /w/y errno 13 (EACCES)"), watch)
        assertEquals(emptySet(), kernel.watched())
    }

    @Test
    fun `an instance the system will not open is Refused with its errno`() {
        val kernel = FakeInotifyCalls(existing = setOf("/w/x"), initErrno = Errno.EMFILE.linux)

        val watch = SharedInotify(kernel).subscribe(mapOf(Path("/w/x") to setOf("a")))

        assertEquals(FolderWatch.Refused("inotify_init1 errno 24 (EMFILE)"), watch)
        assertEquals(emptySet(), kernel.openFds())
    }

    @Test
    fun `a wake the system will not open closes the instance and is Refused with its errno`() {
        val kernel = FakeInotifyCalls(existing = setOf("/w/x"), eventfdErrno = Errno.EMFILE.linux)

        val watch = SharedInotify(kernel).subscribe(mapOf(Path("/w/x") to setOf("a")))

        assertEquals(FolderWatch.Refused("eventfd errno 24 (EMFILE)"), watch)
        assertEquals(emptySet(), kernel.openFds())
        assertEquals(emptySet(), kernel.watched())
    }

    @Test
    fun `a file past the watch limit makes its watcher Refused`() = runBlocking {
        val kernel = FakeInotifyCalls(existing = setOf("/w/x", "/w/x/a"), watchLimit = 1)
        val watch = assertIs<FolderWaker>(SharedInotify(kernel).subscribe(mapOf(Path("/w/x") to setOf("a"))))

        assertEquals(Wake.Refused, watch.next(WatchWaits))
        assertEquals("inotify_add_watch /w/x/a errno 28 (ENOSPC)", watch.refusedWhy)
        watch.close()
    }

    /** A watcher of /w/x for `a`, with /w above it watched for `x`. */
    private fun watchWithAbove(): FolderWaker = assertIs<FolderWaker>(
        inotify.subscribe(mapOf(Path("/w/x") to setOf("a")), above = mapOf(Path("/w") to setOf("x"))),
    )

    @Test
    fun `the folder on the way moved away in a folder above wakes its watcher to look`() = runBlocking {
        val watch = watchWithAbove()

        kernel.deliver(InotifyRecord(kernel.wdOf("/w"), InotifyEvent.MOVED_FROM.bit, "x"))

        assertEquals(Wake.Look, watch.nextNews())
        watch.close()
    }

    @Test
    fun `another name or a write in a folder above is no news`() = runBlocking {
        val watch = watchWithAbove()
        val above = kernel.wdOf("/w")

        kernel.deliver(InotifyRecord(above, InotifyEvent.CREATE.bit, "other"))
        kernel.deliver(InotifyRecord(above, InotifyEvent.MODIFY.bit, "x"))

        assertEquals(null, withTimeoutOrNull(WAIT_SLICE_MILLIS.milliseconds * 3) { watch.next(WatchWaits) })
        watch.close()
    }

    @Test
    fun `a folder above unmounted wakes its watcher to look and tells no change`() = runBlocking {
        val watch = watchWithAbove()

        kernel.deliver(InotifyRecord(kernel.wdOf("/w"), InotifyEvent.UNMOUNT.bit, null))

        assertEquals(Wake.Look, watch.nextNews())
        watch.close()
    }

    @Test
    fun `a folder above moved itself wakes its watcher to look`() = runBlocking {
        val watch = watchWithAbove()

        kernel.deliver(InotifyRecord(kernel.wdOf("/w"), InotifyEvent.MOVE_SELF.bit, null))

        assertEquals(Wake.Look, watch.nextNews())
        watch.close()
    }

    @Test
    fun `a watcher whose folders above are all watched waits past a quiet slice for news`() = runBlocking {
        val watch = watchWithAbove()

        assertEquals(null, withTimeoutOrNull(WAIT_SLICE_MILLIS.milliseconds * 3) { watch.next(WatchWaits) })
        watch.close()
    }

    @Test
    fun `a watcher whose folders above are all watched still wakes quiet to look again now and then`() = runBlocking {
        val watch = watchWithAbove()

        assertEquals(Wake.Quiet, withTimeout(IDLE_RECHECK_MILLIS.milliseconds * 2) { watch.next(WatchWaits) })
        watch.close()
    }

    @Test
    fun `a watcher with a folder above refused wakes quiet each slice to look again`() = runBlocking {
        val kernel = FakeInotifyCalls(existing = setOf("/w", "/w/x"), forbidden = setOf("/w"))
        val watch = assertIs<FolderWaker>(
            SharedInotify(kernel).subscribe(mapOf(Path("/w/x") to setOf("a")), above = mapOf(Path("/w") to setOf("x"))),
        )

        assertEquals(Wake.Quiet, withTimeout(WAIT_SLICE_MILLIS.milliseconds * 3) { watch.next(WatchWaits) })
        watch.close()
    }

    @Test
    fun `near the watch limit the folders above give way to the file watches`() = runBlocking {
        // Room for the folder and its file, but not for the folder above them.
        val kernel = FakeInotifyCalls(existing = setOf("/w", "/w/x", "/w/x/a"), watchLimit = 2)
        val above = mapOf(Path("/w") to setOf("x"))
        val watch = assertIs<FolderWaker>(SharedInotify(kernel).subscribe(mapOf(Path("/w/x") to setOf("a")), above))

        assertEquals(Wake.Quiet, withTimeout(WAIT_SLICE_MILLIS.milliseconds * 3) { watch.next(WatchWaits) })
        assertEquals(setOf("/w/x", "/w/x/a"), kernel.watched())
        watch.close()
    }

    @Test
    fun `a file made later past the watch limit takes the place of the folders above`() = runBlocking {
        // Room for the folder and the folder above it, so the file made later finds the limit reached.
        val kernel = FakeInotifyCalls(existing = setOf("/w", "/w/x"), watchLimit = 2)
        val above = mapOf(Path("/w") to setOf("x"))
        val watch = assertIs<FolderWaker>(SharedInotify(kernel).subscribe(mapOf(Path("/w/x") to setOf("a")), above))

        kernel.create("/w/x/a")
        kernel.deliver(InotifyRecord(kernel.wdOf("/w/x"), InotifyEvent.CREATE.bit, "a"))

        assertEquals(Wake.Changed, watch.nextNews())
        assertEquals(Wake.Look, watch.nextNews())
        assertEquals(Wake.Quiet, withTimeout(WAIT_SLICE_MILLIS.milliseconds * 3) { watch.next(WatchWaits) })
        assertEquals(setOf("/w/x", "/w/x/a"), kernel.watched())
        watch.close()
    }

    @Test
    fun `a watch past the limit takes the place of the folders above of another watch`() = runBlocking {
        // Room for one watch's folder, file and folder above, and the other's folder, but not its file.
        val kernel = FakeInotifyCalls(existing = setOf("/w", "/w/x", "/w/x/a", "/w/y", "/w/y/b"), watchLimit = 4)
        val inotify = SharedInotify(kernel)
        val first = assertIs<FolderWaker>(
            inotify.subscribe(mapOf(Path("/w/x") to setOf("a")), above = mapOf(Path("/w") to setOf("x"))),
        )

        val second = assertIs<FolderWaker>(inotify.subscribe(mapOf(Path("/w/y") to setOf("b"))))

        assertEquals(Wake.Quiet, withTimeout(WAIT_SLICE_MILLIS.milliseconds * 3) { second.next(WatchWaits) })
        assertEquals(Wake.Look, withTimeout(WAIT_SLICE_MILLIS.milliseconds * 3) { first.next(WatchWaits) })
        assertEquals(Wake.Quiet, withTimeout(WAIT_SLICE_MILLIS.milliseconds * 3) { first.next(WatchWaits) })
        assertEquals(setOf("/w/x", "/w/x/a", "/w/y", "/w/y/b"), kernel.watched())
        first.close()
        second.close()
    }

    @Test
    fun `a watch waiting for news wakes to look once its folders above are given up`() = runBlocking {
        val kernel = FakeInotifyCalls(existing = setOf("/w", "/w/x", "/w/x/a", "/w/y", "/w/y/b"), watchLimit = 4)
        val inotify = SharedInotify(kernel)
        val first = assertIs<FolderWaker>(
            inotify.subscribe(mapOf(Path("/w/x") to setOf("a")), above = mapOf(Path("/w") to setOf("x"))),
        )
        val waiting = async { first.next(WatchWaits) }
        delay(WAIT_SLICE_MILLIS.milliseconds)

        val second = assertIs<FolderWaker>(inotify.subscribe(mapOf(Path("/w/y") to setOf("b"))))

        // What the folders above would have told is no longer told, so it has to look.
        assertEquals(Wake.Look, withTimeout(WAIT_SLICE_MILLIS.milliseconds * 3) { waiting.await() })
        first.close()
        second.close()
    }

    @Test
    fun `closing a watcher removes a watch above it held under two spellings`() {
        val kernel = FakeInotifyCalls(existing = setOf("/w", "/w/x"), sameAs = mapOf("/w/x/.." to "/w"))
        val above = mapOf(Path("/w") to setOf("x"), Path("/w/x/..") to setOf("x"))
        val watch = assertIs<FolderWaker>(SharedInotify(kernel).subscribe(mapOf(Path("/w/x") to setOf("a")), above))

        watch.close()

        assertEquals(emptySet(), kernel.watched())
    }

    @Test
    fun `closing a watcher removes its watches above`() {
        val watch = watchWithAbove()

        watch.close()

        assertEquals(emptySet(), kernel.watched())
    }
}

/**
 * inotify as the kernel keeps it, in memory: one watch per path given the lowest number free, at most [watchLimit] of
 * them as `max_user_watches` allows, an IN_IGNORED queued for each removed watch, and events readable only once
 * delivered. A [forbidden] path is refused as EACCES, and `inotify_init1` and `eventfd` fail with [initErrno] and
 * [eventfdErrno] where given. A path in [sameAs] is another spelling of the folder it maps to, so both get that
 * folder's one watch.
 */
private class FakeInotifyCalls(
    existing: Set<String>,
    private val watchLimit: Int = Int.MAX_VALUE,
    private val forbidden: Set<String> = emptySet(),
    private val initErrno: Int? = null,
    private val eventfdErrno: Int? = null,
    private val sameAs: Map<String, String> = emptyMap(),
) : InotifyCalls {
    private val lock = reentrantLock()
    private val existing = existing.toMutableSet()
    private var nextFd = 3
    private val fds = mutableSetOf<Int>()
    private val watches = mutableMapOf<String, Int>()
    private val queued = mutableListOf<InotifyRecord>()
    private val readable = mutableListOf<InotifyRecord>()
    private val news = Channel<Unit>(Channel.CONFLATED)

    fun wdOf(path: String): Int = lock.withLock { watches.getValue(path) }

    fun watched(): Set<String> = lock.withLock { watches.keys.toSet() }

    fun openFds(): Set<Int> = lock.withLock { fds.toSet() }

    fun create(path: String): Unit = lock.withLock { existing += path }

    fun queue(record: InotifyRecord): Unit = lock.withLock { queued += record }

    /** Makes what is queued, and then [record], readable. */
    fun deliver(record: InotifyRecord? = null) {
        lock.withLock {
            readable += queued
            queued.clear()
            if (record != null) readable += record
        }
        val _ = news.trySend(Unit)
    }

    override fun inotifyInit(): Int = lock.withLock {
        initErrno?.let { return -it }
        nextFd++.also { fds += it }
    }

    override fun eventfd(): Int = lock.withLock {
        eventfdErrno?.let { return -it }
        nextFd++.also { fds += it }
    }

    override fun addWatch(
        fd: Int,
        path: String,
        mask: Int,
    ): AddedWatch = lock.withLock {
        val path = sameAs[path] ?: path
        if (path !in existing) return AddedWatch.Missing
        if (path in forbidden) return AddedWatch.Refused(callFailed("inotify_add_watch $path", Errno.EACCES.linux))
        if (path !in watches && watches.size >= watchLimit) {
            return AddedWatch.LimitReached(callFailed("inotify_add_watch $path", Errno.ENOSPC.linux))
        }
        val wd = watches[path] ?: generateSequence(1) { it + 1 }.first { it !in watches.values }
        watches[path] = wd
        AddedWatch.Added(wd)
    }

    override fun removeWatch(
        fd: Int,
        wd: Int,
    ): Unit = lock.withLock {
        watches.entries.removeAll { it.value == wd }
        queued += InotifyRecord(wd, InotifyEvent.IGNORED.bit, null)
    }

    override fun await(
        fds: InotifyFds,
        millis: Int,
    ): InotifyWait {
        if (lock.withLock { readable.isEmpty() }) {
            runBlocking { withTimeoutOrNull(millis.milliseconds) { news.receive() } }
        }
        return if (lock.withLock { readable.isEmpty() }) InotifyWait.Quiet else InotifyWait.Ready
    }

    override fun read(fd: Int): List<InotifyRecord> = lock.withLock { readable.toList().also { readable.clear() } }

    override fun wake(fds: InotifyFds) {
        val _ = news.trySend(Unit)
    }

    override fun close(fd: Int): Unit = lock.withLock { fds -= fd }
}
