package com.fromwau.kern.socket

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.ULongVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.value
import platform.linux.EFD_CLOEXEC
import platform.linux.EFD_NONBLOCK
import platform.linux.EPOLLERR
import platform.linux.EPOLLHUP
import platform.linux.EPOLLIN
import platform.linux.EPOLLONESHOT
import platform.linux.EPOLLOUT
import platform.linux.EPOLLRDHUP
import platform.linux.EPOLL_CLOEXEC
import platform.linux.EPOLL_CTL_ADD
import platform.linux.EPOLL_CTL_DEL
import platform.linux.EPOLL_CTL_MOD
import platform.linux.epoll_create1
import platform.linux.epoll_ctl
import platform.linux.epoll_event
import platform.linux.epoll_wait
import platform.linux.eventfd
import platform.posix.EINTR
import platform.posix.close as closeFd
import platform.posix.errno
import platform.posix.pthread_create
import platform.posix.pthread_detach
import platform.posix.pthread_equal
import platform.posix.pthread_join
import platform.posix.pthread_self
import platform.posix.pthread_t
import platform.posix.pthread_tVar
import platform.posix.write
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.decrementAndFetch
import kotlin.concurrent.atomics.incrementAndFetch

internal actual val systemPollerCalls: PollerCalls = PosixPollerCalls

/** epoll and eventfd through Kotlin/Native's bindings of libc. */
@OptIn(ExperimentalForeignApi::class)
private object PosixPollerCalls : PollerCalls {
    override fun open(): Result<PollerFds, SocketError> = memScoped {
        val epoll = epoll_create1(EPOLL_CLOEXEC)
        if (epoll < 0) return Err(failed("epoll_create1"))
        val wake = eventfd(0.convert(), EFD_NONBLOCK or EFD_CLOEXEC)
        if (wake < 0) {
            val error = failed("eventfd")
            closeFd(epoll)
            return Err(error)
        }
        val event = alloc<epoll_event> {
            events = EPOLLIN.convert()
            data.u64 = WAKE_ID.convert()
        }
        if (epoll_ctl(epoll, EPOLL_CTL_ADD, wake, event.ptr) < 0) {
            val error = failed("epoll_ctl")
            closeFd(wake)
            closeFd(epoll)
            return Err(error)
        }
        Ok(PollerFds(epoll, wake))
    }

    override fun arm(
        epoll: Int,
        fd: Int,
        event: PollEvent,
        add: Boolean,
    ): EmptyResult<SocketError> = memScoped {
        val readable = if (event.readable) EPOLLIN or EPOLLRDHUP else 0u
        val writable = if (event.writable) EPOLLOUT else 0u
        val wanted = alloc<epoll_event> {
            events = (readable or writable or EPOLLONESHOT).convert()
            data.u64 = event.id.convert()
        }
        val operation = if (add) EPOLL_CTL_ADD else EPOLL_CTL_MOD
        if (epoll_ctl(epoll, operation, fd, wanted.ptr) < 0) Err(failed("epoll_ctl")) else Ok(Unit)
    }

    override fun disarm(
        epoll: Int,
        fd: Int,
    ) {
        val _ = epoll_ctl(epoll, EPOLL_CTL_DEL, fd, null)
    }

    override fun await(epoll: Int): Result<List<PollEvent>, SocketError> = memScoped {
        val events = allocArray<epoll_event>(BATCH)
        val count = epoll_wait(epoll, events, BATCH, -1)
        if (count < 0) return if (errno == EINTR) Ok(emptyList()) else Err(failed("epoll_wait"))
        Ok(List(count) { index -> pollEvent(events[index].data.u64.toLong(), events[index].events) })
    }

    override fun wake(fds: PollerFds) {
        memScoped {
            val one = alloc<ULongVar> { value = 1u }
            // Fails only once the counter is near overflow, which leaves the descriptor readable all the same.
            val _ = write(fds.wake, one.ptr, ULong.SIZE_BYTES.convert())
        }
    }

    override fun close(fds: PollerFds) {
        closeFd(fds.wake)
        closeFd(fds.epoll)
    }

    override fun startThread(
        name: String,
        body: () -> Unit,
    ): Result<PollerThread, SocketError> = startPollerThread(name, body)

    private fun failed(name: String): SocketError = SocketError.Failed("$name: ${reason(errno)}")

    private const val BATCH = 64
}

/** What [events] of the descriptor numbered [id] say: an error or a hang-up wakes its reader and its writer. */
private fun pollEvent(
    id: Long,
    events: UInt,
): PollEvent {
    val failed = events and (EPOLLERR or EPOLLHUP) != 0u
    return PollEvent(
        id = id,
        readable = failed || events and (EPOLLIN or EPOLLRDHUP) != 0u,
        writable = failed || events and EPOLLOUT != 0u,
    )
}

/**
 * Runs [body] on a new thread, left unnamed: a thread Linux starts from it, such as a coroutine dispatcher's worker,
 * would inherit the name.
 */
@OptIn(ExperimentalForeignApi::class, ExperimentalAtomicApi::class)
internal actual fun startPollerThread(
    name: String,
    body: () -> Unit,
): Result<PollerThread, SocketError> = memScoped {
    val reference = StableRef.create {
        val _ = runningPollerThreads.incrementAndFetch()
        try {
            body()
        } finally {
            val _ = runningPollerThreads.decrementAndFetch()
        }
    }
    val thread = alloc<pthread_tVar>()
    val failure = pthread_create(thread.ptr, null, staticCFunction(::runThread), reference.asCPointer())
    if (failure != 0) {
        reference.dispose()
        return Err(SocketError.Failed("pthread_create: ${reason(failure)}"))
    }
    Ok(PosixPollerThread(thread.value))
}

/** How many poller threads run their body now, which a test counts since the threads are unnamed. */
@OptIn(ExperimentalAtomicApi::class)
internal val runningPollerThreads = AtomicInt(0)

@OptIn(ExperimentalForeignApi::class)
private fun runThread(argument: COpaquePointer?): COpaquePointer? {
    val reference = argument?.asStableRef<() -> Unit>() ?: return null
    val body = reference.get()
    reference.dispose()
    body()
    return null
}

@OptIn(ExperimentalForeignApi::class)
private class PosixPollerThread(private val thread: pthread_t) : PollerThread {
    override val isCurrent: Boolean get() = pthread_equal(pthread_self(), thread) != 0

    override fun join() {
        val _ = pthread_join(thread, null)
    }

    override fun detach() {
        val _ = pthread_detach(thread)
    }
}
