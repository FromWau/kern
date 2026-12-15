package com.fromwau.kern.socket

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.onError

/** Listens at [path], where nothing answers. */
internal fun listenAt(
    path: Path,
    calls: SocketCalls = systemSocketCalls,
    poller: SharedPoller = com.fromwau.kern.socket.poller,
): Result<Listener, ListenError> {
    val pathBytes = socketPathBytes(path) ?: return Err(ListenError.PathTooLong(path))
    val fd = calls.open()
    if (fd < 0) return Err(SocketCall.Socket.listenFailed(-fd))
    val bound = calls.bind(fd, pathBytes)
    val listening = if (bound < 0) bound else calls.listen(fd)
    val refusal = when {
        bound < 0 -> failedBind(-bound, path)
        listening < 0 -> SocketCall.Listen.listenFailed(-listening)
        else -> null
    }
    if (refusal != null) {
        calls.close(fd)
        return Err(refusal)
    }
    val readiness = poller.register(fd).getOrElse {
        calls.close(fd)
        return Err(it.asListenError())
    }
    return Ok(SystemListener(fd, readiness, calls, poller))
}

/** A non-blocking listening socket [fd], accepting through [calls] and waiting on its [readiness]. */
internal class SystemListener(
    private val fd: Int,
    private val readiness: SharedPoller.Readiness,
    private val calls: SocketCalls,
    private val poller: SharedPoller,
) : Listener {
    private val users = Users(release = ::release)

    override suspend fun accept(): Result<Connection, SocketError> {
        if (!users.enter()) return Err(SocketError.Closed)
        try {
            while (true) {
                val client = calls.accept(fd)
                if (client >= 0) return calls.connection(client, poller)
                when (val failure = failedAccept(-client)) {
                    FailedAccept.Interrupted -> continue
                    FailedAccept.NothingYet -> {
                        users.awaitUnlessClosed { readiness.awaitReadable() }.onError { return Err(it) }
                    }
                    is FailedAccept.GaveUp -> return Err(failure.error)
                }
            }
        } finally {
            users.leave()
        }
    }

    override fun close() {
        users.close()
    }

    private fun release() {
        readiness.forget()
        calls.close(fd)
    }
}
