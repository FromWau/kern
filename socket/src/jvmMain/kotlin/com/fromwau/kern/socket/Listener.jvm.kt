package com.fromwau.kern.socket

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.onError
import java.lang.foreign.Arena

internal actual fun listenAt(path: String): Result<Listener, ListenError> {
    unableToReach?.let { return Err(ListenError.Unsupported(it)) }
    return Arena.ofConfined().use { arena ->
        val call = LibC.Call(arena)
        val address = LibC.address(arena, path) ?: return Err(ListenError.Failed(LibC.reason(Errno.ENAMETOOLONG)))
        val fd = LibC.socket(call)
        if (fd < 0) return Err(ListenError.Failed(LibC.reason(call.errno)))
        if (LibC.bind(call, fd, address) != 0 || LibC.listen(call, fd) != 0) {
            val errno = call.errno
            LibC.close(fd)
            return when (Errno.fromOrNull(errno)) {
                Errno.EADDRINUSE -> Err(ListenError.InUse(path))
                else -> Err(ListenError.Failed(LibC.reason(errno)))
            }
        }
        val readiness = poller.register(fd).getOrElse {
            LibC.close(fd)
            return Err(it.asListenError())
        }
        Ok(FfmListener(fd, readiness))
    }
}

/** A non-blocking listening socket [fd], accepting with `accept4` and waiting on its [readiness]. */
private class FfmListener(
    private val fd: Int,
    private val readiness: SharedPoller.Readiness,
) : Listener {
    private val users = Users(release = ::release)

    override suspend fun accept(): Result<Connection, SocketError> {
        if (!users.enter()) return Err(SocketError.Closed)
        // Not confined: the accept may go on on another thread after it waited.
        val call = LibC.Call(Arena.ofAuto())
        try {
            while (true) {
                val client = LibC.accept(call, fd)
                if (client >= 0) return ffmConnection(client)
                when (Errno.fromOrNull(call.errno)) {
                    Errno.EINTR -> continue
                    Errno.EAGAIN -> users.awaitUnlessClosed { readiness.awaitReadable() }.onError { return Err(it) }
                    else -> return Err(SocketError.Failed(LibC.reason(call.errno)))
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
        LibC.close(fd)
    }
}
