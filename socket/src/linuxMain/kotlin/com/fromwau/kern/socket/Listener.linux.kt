package com.fromwau.kern.socket

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.onError
import com.fromwau.kern.socket.libc.kern_socket_accept
import com.fromwau.kern.socket.libc.kern_socket_open
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import platform.linux.sockaddr_un
import platform.posix.bind
import platform.posix.errno
import platform.posix.listen
import platform.posix.sockaddr
import platform.posix.close as closeFd

@OptIn(ExperimentalForeignApi::class)
internal actual fun listenAt(path: String): Result<Listener, ListenError> {
    val fd = kern_socket_open()
    if (fd < 0) return Err(SocketCall.Socket.listenFailed(errno))
    val refusal = memScoped {
        val address = socketAddress(path) ?: return@memScoped ListenError.PathTooLong(path)
        when {
            bind(fd, address.ptr.reinterpret<sockaddr>(), sizeOf<sockaddr_un>().convert()) != 0 ->
                failedBind(errno, path)
            listen(fd, LISTEN_BACKLOG) != 0 -> SocketCall.Listen.listenFailed(errno)
            else -> null
        }
    }
    if (refusal != null) {
        closeFd(fd)
        return Err(refusal)
    }
    val readiness = poller.register(fd).getOrElse {
        closeFd(fd)
        return Err(it.asListenError())
    }
    return Ok(PosixListener(fd, readiness))
}

/** A non-blocking listening socket [fd], accepting with `accept4` and waiting on its [readiness]. */
private class PosixListener(
    private val fd: Int,
    private val readiness: SharedPoller.Readiness,
) : Listener {
    private val users = Users(release = ::release)

    @OptIn(ExperimentalForeignApi::class)
    override suspend fun accept(): Result<Connection, SocketError> {
        if (!users.enter()) return Err(SocketError.Closed)
        try {
            while (true) {
                val client = kern_socket_accept(fd)
                if (client >= 0) return posixConnection(client)
                when (val failure = failedAccept(errno)) {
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
        closeFd(fd)
    }
}
