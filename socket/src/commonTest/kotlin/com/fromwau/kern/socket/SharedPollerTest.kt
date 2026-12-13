package com.fromwau.kern.socket

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.map
import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.linuxNumber
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** [SharedPoller]'s lifecycle over [FakePollerCalls], an epoll kept in memory with real threads. */
class SharedPollerTest {
    private val kernel = FakePollerCalls()
    private val poller = SharedPoller(kernel)

    @Test
    fun `the first registration opens one epoll and one thread which a second shares`() {
        val first = poller.register(SOCKET).assertSuccess()
        val second = poller.register(OTHER_SOCKET).assertSuccess()

        assertEquals(1, kernel.opened)
        assertEquals(1, kernel.running())
        assertEquals(2, kernel.openFds().size)
        first.forget()
        second.forget()
    }

    @Test
    fun `forgetting the last registration closes the epoll and its wake and ends the thread`() {
        val first = poller.register(SOCKET).assertSuccess()
        val second = poller.register(OTHER_SOCKET).assertSuccess()

        first.forget()
        assertEquals(1, kernel.running())
        second.forget()

        assertEquals(emptySet(), kernel.openFds())
        assertEquals(0, kernel.running())
        assertEquals(emptySet(), kernel.armed())
        assertEquals(listOf(ThreadEnd.Joined), kernel.threadEnds())
    }

    @Test
    fun `a registration after the last was forgotten opens a new epoll`() {
        poller.register(SOCKET).assertSuccess().forget()

        val again = poller.register(SOCKET).assertSuccess()

        assertEquals(2, kernel.opened)
        assertEquals(1, kernel.running())
        again.forget()
        assertEquals(0, kernel.running())
    }

    @Test
    fun `a wait arms its descriptor one-shot and returns once the epoll reports it`() = runBlocking<Unit> {
        val readiness = poller.register(SOCKET).assertSuccess()
        val waiting = async(Dispatchers.Default) { readiness.awaitReadable() }
        eventually { SOCKET in kernel.armed() }

        kernel.report(SOCKET, readable = true)

        assertEquals(Ok(Unit), withTimeout(SETTLE) { waiting.await() })
        readiness.forget()
    }

    @Test
    fun `a reader and a writer on one descriptor are each woken by their own event`() = runBlocking<Unit> {
        val readiness = poller.register(SOCKET).assertSuccess()
        val reading = async(Dispatchers.Default) { readiness.awaitReadable() }
        val writing = async(Dispatchers.Default) { readiness.awaitWritable() }
        eventually { kernel.interestOf(SOCKET) == PollEvent(readiness.id, readable = true, writable = true) }

        kernel.report(SOCKET, writable = true)
        assertEquals(Ok(Unit), withTimeout(SETTLE) { writing.await() })
        eventually { kernel.interestOf(SOCKET) == PollEvent(readiness.id, readable = true, writable = false) }
        assertTrue(reading.isActive)
        kernel.report(SOCKET, readable = true)

        assertEquals(Ok(Unit), withTimeout(SETTLE) { reading.await() })
        readiness.forget()
    }

    @Test
    fun `an epoll that will not open is the error and starts no thread`() {
        val tooMany = SocketError.Failed(SocketCall.EpollCreate, SystemCause.TooManyOpenFiles, Errno.EMFILE.linuxNumber)
        kernel.epollCreateErrno = Errno.EMFILE.linuxNumber

        assertEquals(Err(tooMany), poller.register(SOCKET).map { })
        assertEquals(0, kernel.running())
    }

    @Test
    fun `an eventfd that will not open closes the epoll and is the error`() {
        val tooMany = SocketError.Failed(SocketCall.EventFd, SystemCause.TooManyOpenFiles, Errno.EMFILE.linuxNumber)
        kernel.eventfdErrno = Errno.EMFILE.linuxNumber

        assertEquals(Err(tooMany), poller.register(SOCKET).map { })
        assertEquals(1, kernel.opened)
        assertEquals(emptySet(), kernel.openFds())
        assertEquals(0, kernel.running())
    }

    @Test
    fun `a wake the epoll will not hold closes both and is the error`() {
        val noMemory = SocketError.Failed(SocketCall.EpollCtl, SystemCause.NoResources, Errno.ENOMEM.linuxNumber)
        kernel.addWakeErrno = Errno.ENOMEM.linuxNumber

        assertEquals(Err(noMemory), poller.register(SOCKET).map { })
        assertEquals(1, kernel.opened)
        assertEquals(emptySet(), kernel.openFds())
        assertEquals(0, kernel.running())
    }

    @Test
    fun `a thread that will not start closes the epoll it was for`() {
        val noThread = SocketError.Failed(SocketCall.ThreadCreate, SystemCause.NoResources, Errno.EAGAIN.linuxNumber)
        kernel.threadFailure = noThread

        assertEquals(Err(noThread), poller.register(SOCKET).map { })
        assertEquals(emptySet(), kernel.openFds())
    }

    @Test
    fun `a failed wait hands its error to every waiter and the next registration opens a new epoll`() =
        runBlocking<Unit> {
            val readiness = poller.register(SOCKET).assertSuccess()
            val waiting = async(Dispatchers.Default) { readiness.awaitReadable() }
            eventually { SOCKET in kernel.armed() }

            val badFd = SocketError.Failed(SocketCall.EpollWait, SystemCause.BadDescriptor, Errno.EBADF.linuxNumber)
            kernel.failWait(badFd)

            assertEquals(Err(badFd), withTimeout(SETTLE) { waiting.await() })
            assertEquals(Err(badFd), readiness.awaitWritable())
            val fresh = poller.register(OTHER_SOCKET).assertSuccess()
            assertEquals(2, kernel.opened)
            readiness.forget()
            fresh.forget()
            assertEquals(emptySet(), kernel.openFds())
            assertEquals(0, kernel.running())
        }

    @Test
    fun `a socket closed on the poller thread itself still closes the epoll once the thread ends`() =
        runBlocking<Unit> {
            val readiness = poller.register(SOCKET).assertSuccess()
            // Unconfined: the wait resumes on the thread that reports it, the poller's own.
            val waiting = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                readiness.awaitReadable().assertSuccess()
                readiness.forget()
            }
            eventually { SOCKET in kernel.armed() }

            kernel.report(SOCKET, readable = true)

            withTimeout(SETTLE) { waiting.join() }
            eventually { kernel.openFds().isEmpty() && kernel.running() == 0 }
            assertEquals(listOf(ThreadEnd.Detached), kernel.threadEnds())
        }

    @Test
    fun `a cancelled wait leaves its descriptor armed for nobody and no waiter behind`() = runBlocking<Unit> {
        val readiness = poller.register(SOCKET).assertSuccess()
        val waiting = launch(Dispatchers.Default) { readiness.awaitReadable().assertSuccess() }
        eventually { SOCKET in kernel.armed() }

        waiting.cancel()
        waiting.join()
        kernel.report(SOCKET, readable = true)
        delay(SETTLE_EVENTS)

        assertEquals(emptySet(), kernel.armed())
        readiness.forget()
        assertEquals(0, kernel.running())
    }

    private companion object {
        const val SOCKET = 40
        const val OTHER_SOCKET = 41
        val SETTLE = 5.seconds
        val SETTLE_EVENTS = 50.milliseconds
    }
}

/**
 * epoll as the kernel keeps it, in memory: an interest per descriptor that a report consumes, as one-shot arming does,
 * a wake that stays readable once written, and waits that block a real thread until a report or the wake.
 */
internal class FakePollerCalls : PollerCalls {
    private val wakeEvent = PollEvent(WAKE_ID, readable = true, writable = false)

    private val lock = reentrantLock()
    private var nextFd = 3
    private val fds = mutableSetOf<Int>()
    private val interests = mutableMapOf<Int, PollEvent>()
    private val woken = mutableSetOf<Int>()
    private val waits = Channel<Result<List<PollEvent>, SocketError.Failed>>(Channel.UNLIMITED)
    private var threads = 0
    private val ends = mutableListOf<ThreadEnd>()

    var epollCreateErrno: Int? = null
    var eventfdErrno: Int? = null
    var addWakeErrno: Int? = null
    var threadFailure: SocketError.Failed? = null
    var opened = 0
        private set

    fun openFds(): Set<Int> = lock.withLock { fds.toSet() }

    fun armed(): Set<Int> = lock.withLock { interests.keys.toSet() }

    fun interestOf(fd: Int): PollEvent? = lock.withLock { interests[fd] }

    fun running(): Int = lock.withLock { threads }

    /** How each thread the poller started was let go: joined by a caller, or detached to free itself. */
    fun threadEnds(): List<ThreadEnd> = lock.withLock { ends.toList() }

    /** Makes [fd] report what of [readable] and [writable] it was armed for, consuming its one-shot interest. */
    fun report(
        fd: Int,
        readable: Boolean = false,
        writable: Boolean = false,
    ) {
        val event = lock.withLock {
            val interest = interests.remove(fd) ?: return
            PollEvent(interest.id, readable && interest.readable, writable && interest.writable)
        }
        val _ = waits.trySend(Ok(listOf(event)))
    }

    fun failWait(error: SocketError.Failed) {
        val _ = waits.trySend(Err(error))
    }

    override fun epollCreate(): Int = lock.withLock {
        epollCreateErrno?.let { return -it }
        opened++
        nextFd++.also { fds += it }
    }

    override fun eventfd(): Int = lock.withLock {
        eventfdErrno?.let { return -it }
        nextFd++.also { fds += it }
    }

    override fun addWake(
        epoll: Int,
        wake: Int,
    ): Int = lock.withLock {
        check(epoll in fds && wake in fds) { "added wake $wake to $epoll, one of them closed" }
        addWakeErrno?.let { -it } ?: 0
    }

    override fun arm(
        epoll: Int,
        fd: Int,
        event: PollEvent,
        add: Boolean,
    ): EmptyResult<SocketError.Failed> = lock.withLock {
        check(epoll in fds) { "armed on closed epoll $epoll" }
        interests[fd] = event
        Ok(Unit)
    }

    override fun disarm(
        epoll: Int,
        fd: Int,
    ): Unit = lock.withLock {
        check(epoll in fds) { "disarmed on closed epoll $epoll" }
        interests -= fd
    }

    override fun await(epoll: Int): Result<List<PollEvent>, SocketError.Failed> {
        check(lock.withLock { epoll in fds }) { "waited on closed epoll $epoll" }
        if (lock.withLock { epoll in woken }) return Ok(listOf(wakeEvent))
        return runBlocking { waits.receive() }
    }

    override fun wake(fds: PollerFds) {
        lock.withLock { woken += fds.epoll }
        val _ = waits.trySend(Ok(listOf(wakeEvent)))
    }

    override fun close(fd: Int): Unit = lock.withLock {
        fds -= fd
    }

    override fun startThread(
        name: String,
        body: () -> Unit,
    ): Result<PollerThread, SocketError.Failed> {
        threadFailure?.let { return Err(it) }
        lock.withLock { threads++ }
        return startPollerThread(name) {
            body()
            lock.withLock { threads-- }
        }.map { RecordedThread(it) }
    }

    private inner class RecordedThread(private val thread: PollerThread) : PollerThread {
        override val isCurrent: Boolean get() = thread.isCurrent

        override fun join() {
            thread.join()
            lock.withLock { ends += ThreadEnd.Joined }
        }

        override fun detach() {
            thread.detach()
            lock.withLock { ends += ThreadEnd.Detached }
        }
    }
}

internal enum class ThreadEnd {
    Joined,
    Detached,
}
