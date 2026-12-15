package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.test.support.linuxNumber
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.milliseconds

class SharedInotifyTest {
    private val kernel = FakeInotifyCalls(existing = setOf("/w", "/w/x", "/w/y", "/w/z"))
    private val inotify = SharedInotify(kernel)

    private fun watch(folders: Map<String, Set<OsString>>): FolderWaker =
        assertIs<FolderWaker>(inotify.subscribe(folders.mapKeys { Path(it.key) }))

    private fun names(vararg names: String): Set<OsString> = names.mapTo(linkedSetOf(), ::OsString)

    @Test
    fun `a watch two watchers share stays until the last of them closes`() = runBlocking {
        val first = watch(mapOf("/w/x" to names("a")))
        val second = watch(mapOf("/w/x" to names("a")))
        val wd = kernel.wdOf("/w/x")

        first.close()
        kernel.deliver(InotifyRecord(wd, InotifyEvent.MODIFY.bit, OsString("a")))

        assertEquals(Wake.Changed, second.nextNews())
        second.close()
        assertEquals(emptySet(), kernel.watched())
        assertEquals(emptySet(), kernel.openFds())
    }

    @Test
    fun `two spellings of one folder share one watch`() {
        val kernel = FakeInotifyCalls(existing = setOf("/w", "/w/x"), sameAs = mapOf("/w/./x" to "/w/x"))
        val inotify = SharedInotify(kernel)
        val first = assertIs<FolderWaker>(inotify.subscribe(mapOf(Path("/w/x") to names("a"))))
        val second = assertIs<FolderWaker>(inotify.subscribe(mapOf(Path("/w/./x") to names("a"))))

        assertEquals(setOf(Path("/w/x")), kernel.watched())
        first.close()
        assertEquals(setOf(Path("/w/x")), kernel.watched())
        second.close()
        assertEquals(emptySet(), kernel.watched())
    }

    @Test
    fun `an overflow reaches every watcher`() = runBlocking {
        val first = watch(mapOf("/w/x" to names("a")))
        val second = watch(mapOf("/w/y" to names("a")))

        kernel.deliver(InotifyRecord(-1, InotifyEvent.Q_OVERFLOW.bit, null))

        assertEquals(Wake.Overflow, first.nextNews())
        assertEquals(Wake.Overflow, second.nextNews())
        first.close()
        second.close()
    }

    @Test
    fun `an event on a shared watch that a watcher did not ask for is not its news`() = runBlocking {
        val folder = watch(mapOf("/w/x" to names("a")))
        // Watches /w/x as its file, with fewer events than a folder watch asks for.
        val file = watch(mapOf("/w" to names("x")))

        kernel.deliver(InotifyRecord(kernel.wdOf("/w/x"), InotifyEvent.DELETE_SELF.bit, null))

        assertEquals(Wake.FolderGone, folder.nextNews())
        assertEquals(Wake.Quiet, file.next(WatchWaits))
        folder.close()
        file.close()
    }

    @Test
    fun `events of a removed watch are no news to the watch given its number again`() = runBlocking {
        val keeper = watch(mapOf("/w/z" to names("a")))
        val removed = watch(mapOf("/w/x" to names("a")))
        val wd = kernel.wdOf("/w/x")
        kernel.queue(InotifyRecord(wd, InotifyEvent.MODIFY.bit, OsString("a")))
        removed.close()

        val reused = watch(mapOf("/w/y" to names("a")))
        assertEquals(wd, kernel.wdOf("/w/y"))
        kernel.deliver()

        assertEquals(Wake.Quiet, reused.next(WatchWaits))
        kernel.deliver(InotifyRecord(wd, InotifyEvent.CREATE.bit, OsString("a")))
        assertEquals(Wake.Changed, reused.nextNews())
        keeper.close()
        reused.close()
    }

    @Test
    fun `a missing folder after one watched leaves only the watches of the other watchers`() {
        val keeper = watch(mapOf("/w/z" to names("a")))

        val watch = inotify.subscribe(mapOf(Path("/w/x") to names("a"), Path("/w/missing") to names("a")))

        assertEquals(FolderWatch.Missing, watch)
        assertEquals(setOf(Path("/w/z")), kernel.watched())
        keeper.close()
    }

    @Test
    fun `a folder past the watch limit is Refused and leaves no watch behind`() {
        val kernel = FakeInotifyCalls(existing = setOf("/w/x", "/w/y"), watchLimit = 1)

        val watch = SharedInotify(kernel).subscribe(mapOf(Path("/w/x") to names("a"), Path("/w/y") to names("a")))

        assertEquals(WatchRefusal(SystemCause.NoResources, Errno.ENOSPC.linuxNumber), watch)
        assertEquals(emptySet(), kernel.watched())
    }

    @Test
    fun `a folder the system will not watch is Refused with its errno and leaves no watch behind`() {
        val kernel = FakeInotifyCalls(existing = setOf("/w/x", "/w/y"), forbidden = setOf("/w/y"))

        val watch = SharedInotify(kernel).subscribe(mapOf(Path("/w/x") to names("a"), Path("/w/y") to names("a")))

        assertEquals(WatchRefusal(SystemCause.Denied, Errno.EACCES.linuxNumber), watch)
        assertEquals(emptySet(), kernel.watched())
    }

    @Test
    fun `an instance the system will not open is Refused with its errno`() {
        val kernel = FakeInotifyCalls(existing = setOf("/w/x"), initErrno = Errno.EMFILE.linuxNumber)

        val watch = SharedInotify(kernel).subscribe(mapOf(Path("/w/x") to names("a")))

        assertEquals(WatchRefusal(SystemCause.TooManyOpenFiles, Errno.EMFILE.linuxNumber), watch)
        assertEquals(emptySet(), kernel.openFds())
    }

    @Test
    fun `a wake the system will not open closes the instance and is Refused with its errno`() {
        val kernel = FakeInotifyCalls(existing = setOf("/w/x"), eventfdErrno = Errno.EMFILE.linuxNumber)

        val watch = SharedInotify(kernel).subscribe(mapOf(Path("/w/x") to names("a")))

        assertEquals(WatchRefusal(SystemCause.TooManyOpenFiles, Errno.EMFILE.linuxNumber), watch)
        assertEquals(emptySet(), kernel.openFds())
        assertEquals(emptySet(), kernel.watched())
    }

    @Test
    fun `a file past the watch limit makes its watcher Refused`() = runBlocking {
        val kernel = FakeInotifyCalls(existing = setOf("/w/x", "/w/x/a"), watchLimit = 1)
        val watch = assertIs<FolderWaker>(SharedInotify(kernel).subscribe(mapOf(Path("/w/x") to names("a"))))

        assertEquals(Wake.Refused, watch.next(WatchWaits))
        assertEquals(WatchRefusal(SystemCause.NoResources, Errno.ENOSPC.linuxNumber), watch.refusal)
        watch.close()
    }

    /** A watcher of /w/x for `a`, with /w above it watched for `x`. */
    private fun watchWithAbove(): FolderWaker = assertIs<FolderWaker>(
        inotify.subscribe(mapOf(Path("/w/x") to names("a")), above = mapOf(Path("/w") to names("x"))),
    )

    @Test
    fun `the folder on the way moved away in a folder above wakes its watcher to look`() = runBlocking {
        val watch = watchWithAbove()

        kernel.deliver(InotifyRecord(kernel.wdOf("/w"), InotifyEvent.MOVED_FROM.bit, OsString("x")))

        assertEquals(Wake.Look, watch.nextNews())
        watch.close()
    }

    @Test
    fun `another name or a write in a folder above is no news`() = runBlocking {
        val watch = watchWithAbove()
        val above = kernel.wdOf("/w")

        kernel.deliver(InotifyRecord(above, InotifyEvent.CREATE.bit, OsString("other")))
        kernel.deliver(InotifyRecord(above, InotifyEvent.MODIFY.bit, OsString("x")))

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
    fun `a folder above the system will not watch is refused with its cause and errno and leaves no watch behind`() {
        val kernel = FakeInotifyCalls(existing = setOf("/w", "/w/x"), forbidden = setOf("/w"))

        val watch = SharedInotify(kernel).subscribe(
            mapOf(Path("/w/x") to names("a")),
            above = mapOf(Path("/w") to names("x")),
        )

        assertEquals(WatchRefusal(SystemCause.Denied, Errno.EACCES.linuxNumber), watch)
        assertEquals(emptySet(), kernel.watched())
    }

    @Test
    fun `a folder above past the watch limit is refused as NoResources and leaves no watch behind`() {
        // Room for the folder and its file, but not for the folder above them.
        val kernel = FakeInotifyCalls(existing = setOf("/w", "/w/x", "/w/x/a"), watchLimit = 2)
        val above = mapOf(Path("/w") to names("x"))

        val watch = SharedInotify(kernel).subscribe(mapOf(Path("/w/x") to names("a")), above)

        assertEquals(WatchRefusal(SystemCause.NoResources, Errno.ENOSPC.linuxNumber), watch)
        assertEquals(emptySet(), kernel.watched())
    }

    @Test
    fun `a file made later past the watch limit makes its watcher refused`() = runBlocking {
        // Room for the folder and the folder above it, so the file made later finds the limit reached.
        val kernel = FakeInotifyCalls(existing = setOf("/w", "/w/x"), watchLimit = 2)
        val above = mapOf(Path("/w") to names("x"))
        val watch = assertIs<FolderWaker>(SharedInotify(kernel).subscribe(mapOf(Path("/w/x") to names("a")), above))

        kernel.create("/w/x/a")
        kernel.deliver(InotifyRecord(kernel.wdOf("/w/x"), InotifyEvent.CREATE.bit, OsString("a")))

        assertEquals(Wake.Changed, watch.nextNews())
        assertEquals(Wake.Refused, watch.next(WatchWaits))
        assertEquals(WatchRefusal(SystemCause.NoResources, Errno.ENOSPC.linuxNumber), watch.refusal)
        watch.close()
    }

    @Test
    fun `a watch past the limit is refused and leaves the folders above of another watch alone`() = runBlocking {
        // Room for one watch's folder, file and folder above, and the other's folder, but not its file.
        val kernel = FakeInotifyCalls(existing = setOf("/w", "/w/x", "/w/x/a", "/w/y", "/w/y/b"), watchLimit = 4)
        val inotify = SharedInotify(kernel)
        val first = assertIs<FolderWaker>(
            inotify.subscribe(mapOf(Path("/w/x") to names("a")), above = mapOf(Path("/w") to names("x"))),
        )

        val second = assertIs<FolderWaker>(inotify.subscribe(mapOf(Path("/w/y") to names("b"))))

        assertEquals(Wake.Refused, second.next(WatchWaits))
        assertEquals(null, withTimeoutOrNull(WAIT_SLICE_MILLIS.milliseconds * 3) { first.next(WatchWaits) })
        assertEquals(setOf("/w", "/w/x", "/w/x/a", "/w/y").map(::Path).toSet(), kernel.watched())
        second.close()
        assertEquals(setOf("/w", "/w/x", "/w/x/a").map(::Path).toSet(), kernel.watched())
        first.close()
    }

    @Test
    fun `closing a watcher removes a watch above it held under two spellings`() {
        val kernel = FakeInotifyCalls(existing = setOf("/w", "/w/x"), sameAs = mapOf("/w/x/.." to "/w"))
        val above = mapOf(Path("/w") to names("x"), Path("/w/x/..") to names("x"))
        val watch = assertIs<FolderWaker>(SharedInotify(kernel).subscribe(mapOf(Path("/w/x") to names("a")), above))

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
