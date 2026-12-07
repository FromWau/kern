package com.fromwau.kern.socket

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result

/**
 * The errno values the socket calls are judged by, by their Linux x86_64 numbers: one table for the native binding
 * and the JVM's FFM one, so the two cannot judge a failure differently.
 */
internal enum class Errno(val number: Int) {
    ENOENT(2),
    EINTR(4),
    EAGAIN(11),
    EPIPE(32),
    ENAMETOOLONG(36),
    EADDRINUSE(98),
    ECONNRESET(104),
    ECONNREFUSED(111),
    ;

    companion object {
        fun fromOrNull(number: Int): Errno? = entries.firstOrNull { it.number == number }
    }
}

/** Whether a call that failed with [errno] was cut short by a signal, and is made again. */
internal fun interrupted(errno: Int): Boolean = errno == Errno.EINTR.number

/** What a failed `connect` means. */
internal sealed interface FailedConnect {
    /** The listener's backlog is full, which a Unix socket waits out only by asking again. */
    data object BacklogFull : FailedConnect

    data class GaveUp(val error: SocketError) : FailedConnect
}

/** What a `connect` to [path] that failed with [errno] means, [reason] naming an errno. */
internal fun failedConnect(
    errno: Int,
    path: String,
    reason: (Int) -> String,
): FailedConnect = when (Errno.fromOrNull(errno)) {
    Errno.EAGAIN -> FailedConnect.BacklogFull
    Errno.ECONNREFUSED -> FailedConnect.GaveUp(SocketError.Refused(path))
    Errno.ENOENT -> FailedConnect.GaveUp(SocketError.NotFound(path))
    else -> FailedConnect.GaveUp(SocketError.Failed(reason(errno)))
}

/** What a `bind` or `listen` at [path] that failed with [errno] answers, [reason] naming an errno. */
internal fun failedListen(
    errno: Int,
    path: String,
    reason: (Int) -> String,
): ListenError = when (Errno.fromOrNull(errno)) {
    Errno.EADDRINUSE -> ListenError.InUse(path)
    else -> ListenError.Failed(reason(errno))
}

/** What a `recvmsg` that failed with [errno] answers: nothing yet, or the peer is gone. */
internal fun failedReceive(errno: Int): Received = when (Errno.fromOrNull(errno)) {
    Errno.EAGAIN -> Received.NothingYet
    else -> Received.HungUp
}

/** What a `sendmsg` that failed with [errno] answers, [reason] naming an errno. */
internal fun failedSend(
    errno: Int,
    reason: (Int) -> String,
): Sent = when (Errno.fromOrNull(errno)) {
    Errno.EAGAIN -> Sent.NothingYet
    Errno.EPIPE, Errno.ECONNRESET -> Sent.Failed(SocketError.Closed)
    else -> Sent.Failed(SocketError.Failed(reason(errno)))
}

/** What a failed `accept4` means. */
internal sealed interface FailedAccept {
    /** A signal cut it short; it is made again at once. */
    data object Interrupted : FailedAccept

    /** No client is waiting yet; the listener waits until it is readable. */
    data object NothingYet : FailedAccept

    data class GaveUp(val error: SocketError) : FailedAccept
}

/** What an `accept4` that failed with [errno] means, [reason] naming an errno. */
internal fun failedAccept(
    errno: Int,
    reason: (Int) -> String,
): FailedAccept = when (Errno.fromOrNull(errno)) {
    Errno.EINTR -> FailedAccept.Interrupted
    Errno.EAGAIN -> FailedAccept.NothingYet
    else -> FailedAccept.GaveUp(SocketError.Failed(reason(errno)))
}

/** What an `epoll_wait` that failed with [errno] answers: no events where a signal cut it short. */
internal fun failedPollWait(
    errno: Int,
    reason: (Int) -> String,
): Result<List<PollEvent>, SocketError> = when (Errno.fromOrNull(errno)) {
    Errno.EINTR -> Ok(emptyList())
    else -> Err(callFailed("epoll_wait", reason(errno)))
}

/** A failed system [call], with the system's [reason] for it. */
internal fun callFailed(
    call: String,
    reason: String,
): SocketError.Failed = SocketError.Failed("$call: $reason")
