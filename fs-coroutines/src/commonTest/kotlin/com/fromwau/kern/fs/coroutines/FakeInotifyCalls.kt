package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.host.Errno
import com.fromwau.kern.path.Path
import com.fromwau.kern.test.support.linuxNumber
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds

/**
 * inotify as the kernel keeps it, in memory: one watch per path given the lowest number free, at most [watchLimit] of
 * them as `max_user_watches` allows, an IN_IGNORED queued for each removed watch, and events readable only once
 * delivered. A [forbidden] path is refused as EACCES, and `inotify_init1` and `eventfd` fail with [initErrno] and
 * [eventfdErrno] where given. A path in [sameAs] is another spelling of the folder it maps to, so both get that
 * folder's one watch.
 */
internal class FakeInotifyCalls(
    existing: Set<String>,
    private var watchLimit: Int = Int.MAX_VALUE,
    forbidden: Set<String> = emptySet(),
    private val initErrno: Int? = null,
    private val eventfdErrno: Int? = null,
    sameAs: Map<String, String> = emptyMap(),
) : InotifyCalls {
    private val lock = reentrantLock()
    private val existing = existing.mapTo(mutableSetOf(), ::Path)
    private val forbidden = forbidden.map(::Path).toSet()
    private val sameAs = sameAs.entries.associate { (val from = key, val to = value) -> Path(from) to Path(to) }
    private var nextFd = 3
    private val fds = mutableSetOf<Int>()
    private val watches = mutableMapOf<Path, Int>()
    private val queued = mutableListOf<InotifyRecord>()
    private val readable = mutableListOf<InotifyRecord>()
    private val news = Channel<Unit>(Channel.CONFLATED)

    fun wdOf(path: String): Int = lock.withLock { watches.getValue(Path(path)) }

    fun watched(): Set<Path> = lock.withLock { watches.keys.toSet() }

    fun openFds(): Set<Int> = lock.withLock { fds.toSet() }

    fun create(path: String): Unit = lock.withLock { existing += Path(path) }

    fun limitWatches(limit: Int): Unit = lock.withLock { watchLimit = limit }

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
        path: Path,
        mask: Int,
    ): AddedWatch = lock.withLock {
        val path = sameAs[path] ?: path
        if (path !in existing) return AddedWatch.Missing
        if (path in forbidden) return addedWatch(-1, Errno.EACCES.linuxNumber)
        if (path !in watches && watches.size >= watchLimit) return addedWatch(-1, Errno.ENOSPC.linuxNumber)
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
