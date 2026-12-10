package com.fromwau.kern.socket

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result

/**
 * The epoll and eventfd calls and the thread [SharedPoller] runs on, as the JVM's FFM and Kotlin/Native reach them.
 *
 * [epollCreate], [eventfd] and [addWake] answer as the system call does, but with minus the errno where it failed.
 */
internal interface PollerCalls {
    /** A new epoll's descriptor, closed on exec. */
    fun epollCreate(): Int

    /** A new non-blocking eventfd's descriptor, closed on exec. */
    fun eventfd(): Int

    /** 0 once [wake] is in [epoll], reported as [WAKE_ID] whenever it is readable. */
    fun addWake(
        epoll: Int,
        wake: Int,
    ): Int

    /** Arms [fd] one-shot to report [event] once what it asks for holds, adding [fd] to [epoll] where [add]. */
    fun arm(
        epoll: Int,
        fd: Int,
        event: PollEvent,
        add: Boolean,
    ): EmptyResult<SocketError.Failed>

    fun disarm(
        epoll: Int,
        fd: Int,
    )

    /** Blocks until [epoll] reports something; none where a signal cut the wait short. */
    fun await(epoll: Int): Result<List<PollEvent>, SocketError.Failed>

    /** Ends the wait [await] is in on [fds], and every later one at once. */
    fun wake(fds: PollerFds)

    fun close(fd: Int)

    fun startThread(
        name: String,
        body: () -> Unit,
    ): Result<PollerThread, SocketError.Failed> = startPollerThread(name, body)
}

/** An epoll's descriptor and the eventfd beside it that ends its waits. */
internal data class PollerFds(val epoll: Int, val wake: Int)

/** A new epoll holding an eventfd that [PollerCalls.wake] makes readable; closes what it opened where a step fails. */
internal fun PollerCalls.openPoller(): Result<PollerFds, SocketError.Failed> {
    val epoll = epollCreate()
    if (epoll < 0) return Err(SocketCall.EpollCreate.failed(-epoll))
    val wake = eventfd()
    if (wake < 0) {
        close(epoll)
        return Err(SocketCall.EventFd.failed(-wake))
    }
    val added = addWake(epoll, wake)
    if (added < 0) {
        close(wake)
        close(epoll)
        return Err(SocketCall.EpollCtl.failed(-added))
    }
    return Ok(PollerFds(epoll, wake))
}

/** Closes the eventfd, then the epoll it was in. */
internal fun PollerCalls.close(fds: PollerFds) {
    close(fds.wake)
    close(fds.epoll)
}

/** What a descriptor numbered [id] by [SharedPoller] is, or is asked to be: readable, writable or both. */
internal data class PollEvent(val id: Long, val readable: Boolean, val writable: Boolean)

/** The eventfd's number in its epoll; every socket gets a higher one. */
internal const val WAKE_ID: Long = 0

/** The name of the poller's thread on the JVM; Linux native leaves it unnamed. */
internal const val POLLER_THREAD_NAME: String = "kern-socket"

/** A thread [PollerCalls.startThread] started. */
internal interface PollerThread {
    /** Whether the caller runs on this thread. */
    val isCurrent: Boolean

    /** Returns once the thread has ended. */
    fun join()

    /** Lets the system free the thread once it ends, for a thread nobody joins. */
    fun detach()
}

/** Runs [body] on a new thread named [name], which [PollerThread.join] waits for. */
internal expect fun startPollerThread(
    name: String,
    body: () -> Unit,
): Result<PollerThread, SocketError.Failed>

internal expect val systemPollerCalls: PollerCalls

/** The one poller every socket and server of this process waits on. */
internal val poller: SharedPoller = SharedPoller(systemPollerCalls)
