package com.fromwau.kern.socket

import com.fromwau.kern.fs.FileType
import com.fromwau.kern.fs.fileType
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrElse

// Both bindings run on Linux, so an errno is judged by its Linux number on the JVM and natively alike.

/** Whether a call that failed with [errno] was cut short by a signal, and is made again. */
internal fun interrupted(errno: Int): Boolean = errno == Errno.EINTR.valueHere()

/** This call, failed with [errno], with the cause the errno stands for. */
internal fun SocketCall.failed(errno: Int): SocketError.Failed = SocketError.Failed(this, causeOf(errno), errno)

/** This call, failed with [errno], as a [ListenError]. */
internal fun SocketCall.listenFailed(errno: Int): ListenError.Failed =
    ListenError.Failed(this, causeOf(errno), errno)

private fun SocketCall.causeOf(errno: Int): SystemCause =
    if (this == SocketCall.ThreadCreate) SystemCause.ofStartErrno(errno) else SystemCause.ofErrno(errno)

/** What a failed `connect` means. */
internal sealed interface FailedConnect {
    /** The listener's backlog is full, which a Unix socket waits out only by asking again. */
    data object BacklogFull : FailedConnect

    data class GaveUp(val error: SocketError) : FailedConnect
}

/** What a `connect` to [path] that failed with [errno] means. */
internal fun failedConnect(
    errno: Int,
    path: Path,
): FailedConnect = when {
    errno == Errno.EAGAIN.valueHere() -> FailedConnect.BacklogFull
    errno == Errno.ECONNREFUSED.valueHere() -> FailedConnect.GaveUp(SocketError.Refused(path))
    else -> FailedConnect.GaveUp(
        when (SystemCause.ofErrno(errno)) {
            SystemCause.NotFound -> SocketError.NotFound(path)
            SystemCause.Denied -> SocketError.Denied(path)
            else -> SocketCall.Connect.failed(errno)
        },
    )
}

/** What a `bind` at [path] that failed with [errno] answers. */
internal fun failedBind(
    errno: Int,
    path: Path,
): ListenError = when {
    errno == Errno.EADDRINUSE.valueHere() -> ListenError.AlreadyExists(path, typeAt(path))
    errno == Errno.ENAMETOOLONG.valueHere() -> ListenError.PathTooLong(path)
    else -> when (SystemCause.ofErrno(errno)) {
        SystemCause.NotFound -> ListenError.NotFound(path)
        SystemCause.Denied -> ListenError.Denied(path)
        else -> SocketCall.Bind.listenFailed(errno)
    }
}

/** What is at [path], not following a link, or [FileType.Other] where that cannot be looked up. */
private fun typeAt(path: Path): FileType = path.fileType(followLinks = false).getOrElse { FileType.Other }

/** What a `recvmsg` that failed with [errno] answers; an `EINTR` was retried before it got here. */
internal fun failedReceive(errno: Int): Received = when (errno) {
    Errno.EAGAIN.valueHere() -> Received.NothingYet
    Errno.ECONNRESET.valueHere() -> Received.HungUp
    else -> Received.Failed(SocketCall.Receive.failed(errno))
}

/** What is wrong with [path] as a socket's, checked before any system call, or null where nothing is. */
internal fun pathProblemOf(path: Path): PathProblem? {
    val units = path.encodedBytes()
    return when {
        units.isEmpty() -> PathProblem.Empty
        0.toByte() in units -> PathProblem.Nul
        else -> null
    }
}

/** What a `sendmsg` that failed with [errno] answers. */
internal fun failedSend(errno: Int): Sent = when (errno) {
    Errno.EAGAIN.valueHere() -> Sent.NothingYet
    Errno.EPIPE.valueHere(), Errno.ECONNRESET.valueHere() -> Sent.Failed(SocketError.Closed)
    else -> Sent.Failed(SocketCall.Send.failed(errno))
}

/** What a failed `accept4` means. */
internal sealed interface FailedAccept {
    /** A signal cut it short; it is made again at once. */
    data object Interrupted : FailedAccept

    /** No client is waiting yet; the listener waits until it is readable. */
    data object NothingYet : FailedAccept

    data class GaveUp(val error: SocketError) : FailedAccept
}

/** What an `accept4` that failed with [errno] means. */
internal fun failedAccept(errno: Int): FailedAccept = when (errno) {
    Errno.EINTR.valueHere() -> FailedAccept.Interrupted
    Errno.EAGAIN.valueHere() -> FailedAccept.NothingYet
    else -> FailedAccept.GaveUp(SocketCall.Accept.failed(errno))
}

/** What an `epoll_wait` that failed with [errno] answers: no events where a signal cut it short. */
internal fun failedPollWait(errno: Int): Result<List<PollEvent>, SocketError.Failed> =
    if (interrupted(errno)) Ok(emptyList()) else Err(SocketCall.EpollWait.failed(errno))
