package com.fromwau.kern.socket

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.socket.libc.kern_socket_open
import com.fromwau.kern.socket.libc.kern_socket_pair
import com.fromwau.kern.socket.libc.kern_socket_receive
import com.fromwau.kern.socket.libc.kern_socket_send
import com.fromwau.kern.text.encodeUtf8
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.MemScope
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.delay
import platform.linux.sockaddr_un
import platform.posix.AF_UNIX
import platform.posix.EAGAIN
import platform.posix.ECONNREFUSED
import platform.posix.ECONNRESET
import platform.posix.EINTR
import platform.posix.ENAMETOOLONG
import platform.posix.ENOENT
import platform.posix.EPIPE
import platform.posix.F_DUPFD_CLOEXEC
import platform.posix.SHUT_WR
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.iovec
import platform.posix.msghdr
import platform.posix.shutdown
import platform.posix.sockaddr
import platform.posix.strerror
import platform.posix.close as closeFd
import platform.posix.connect as connectFd

@OptIn(ExperimentalForeignApi::class)
internal actual suspend fun connectTo(path: String): Result<Connection, SocketError> {
    val fd = kern_socket_open()
    if (fd < 0) return Err(SocketError.Failed(reason(errno)))
    var connected = false
    try {
        while (true) {
            val answer = memScoped {
                val address = socketAddress(path) ?: return Err(SocketError.Failed(reason(ENAMETOOLONG)))
                val connected = connectFd(fd, address.ptr.reinterpret<sockaddr>(), sizeOf<sockaddr_un>().convert())
                if (connected == 0) 0 else errno
            }
            when (answer) {
                0 -> break
                // The listener's backlog is full, which a Unix socket waits out only by asking again.
                EAGAIN -> delay(BACKLOG_FULL_RETRY)
                ECONNREFUSED -> return Err(SocketError.Refused(path))
                ENOENT -> return Err(SocketError.NotFound(path))
                else -> return Err(SocketError.Failed(reason(answer)))
            }
        }
        connected = true
    } finally {
        if (!connected) closeFd(fd)
    }
    return posixConnection(fd)
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun connectedPair(): Result<Pair<Connection, Connection>, SocketError> {
    val (first, second) = memScoped {
        val ends = allocArray<IntVar>(2)
        if (kern_socket_pair(ends) != 0) return Err(SocketError.Failed(reason(errno)))
        ends[0] to ends[1]
    }
    val one = posixConnection(first).getOrElse {
        closeFd(second)
        return Err(it)
    }
    val other = posixConnection(second).getOrElse {
        one.close()
        return Err(it)
    }
    return Ok(one to other)
}

internal actual fun closeDescriptor(number: Int) {
    val _ = closeFd(number)
}

internal actual fun duplicateDescriptor(number: Int): Result<Int, SocketError> {
    val copy = fcntl(number, F_DUPFD_CLOEXEC, 0)
    return if (copy < 0) Err(SocketError.Failed(reason(errno))) else Ok(copy)
}

/** A `sockaddr_un` naming [path], or null where [path] does not fit in one. */
@OptIn(ExperimentalForeignApi::class)
internal fun MemScope.socketAddress(path: String): sockaddr_un? {
    val bytes = path.encodeUtf8()
    val address = alloc<sockaddr_un>()
    if (bytes.size >= sizeOf<sockaddr_un>() - SUN_PATH_OFFSET) return null
    address.sun_family = AF_UNIX.convert()
    bytes.forEachIndexed { index, byte -> address.sun_path[index] = byte }
    address.sun_path[bytes.size] = 0
    return address
}

/** [fd] as a [Connection] waiting on the shared poller, or closed where the poller will not take it. */
internal fun posixConnection(fd: Int): Result<Connection, SocketError> {
    val readiness = poller.register(fd).getOrElse {
        closeFd(fd)
        return Err(it)
    }
    return Ok(PosixConnection(fd, readiness))
}

/** A non-blocking socket [fd] read and written with `recvmsg` and `sendmsg`, waiting on its [readiness]. */
@OptIn(ExperimentalForeignApi::class)
private class PosixConnection(
    private val fd: Int,
    private val readiness: SharedPoller.Readiness,
) : Connection {
    // Reads run one at a time, so one control buffer serves them all.
    private val control = ByteArray(Rights.CAPACITY)

    override fun receive(
        into: ByteArray,
        fds: MutableList<OwnedFd>,
    ): Received = memScoped {
        into.usePinned { data ->
            control.usePinned { room ->
                val buffer = alloc<iovec> {
                    iov_base = data.addressOf(0)
                    iov_len = minOf(into.size, RECEIVE_BYTES).convert()
                }
                val message = alloc<msghdr>()
                val count = uninterrupted {
                    // Filled in afresh, since recvmsg writes back into it.
                    message.msg_name = null
                    message.msg_namelen = 0u
                    message.msg_iov = buffer.ptr
                    message.msg_iovlen = 1u
                    message.msg_control = room.addressOf(0)
                    message.msg_controllen = control.size.convert()
                    message.msg_flags = 0
                    kern_socket_receive(fd, message.ptr)
                }
                if (count >= 0) Rights.decode(control, message.msg_controllen.toInt()).mapTo(fds, ::OwnedFd)
                when {
                    count > 0 -> Received.Bytes(count.toInt())
                    count == 0L -> Received.HungUp
                    errno == EAGAIN -> Received.NothingYet
                    else -> Received.HungUp
                }
            }
        }
    }

    override suspend fun awaitReadable(): EmptyResult<SocketError> = readiness.awaitReadable()

    override fun send(
        bytes: ByteArray,
        from: Int,
        fds: List<OwnedFd>,
    ): Sent = memScoped {
        val rights = if (fds.isEmpty()) null else Rights.encode(fds.map(OwnedFd::number))
        bytes.usePinned { data ->
            (rights ?: NO_CONTROL).usePinned { room ->
                val buffer = alloc<iovec> {
                    iov_base = data.addressOf(from)
                    iov_len = minOf(bytes.size - from, SEND_BYTES).convert()
                }
                val message = alloc<msghdr> {
                    msg_iov = buffer.ptr
                    msg_iovlen = 1u
                    if (rights != null) {
                        msg_control = room.addressOf(0)
                        msg_controllen = rights.size.convert()
                    }
                }
                val sent = uninterrupted { kern_socket_send(fd, message.ptr) }
                if (sent >= 0) return Sent.Bytes(sent.toInt())
                when (val failure = errno) {
                    EAGAIN -> Sent.NothingYet
                    EPIPE, ECONNRESET -> Sent.Failed(SocketError.Closed)
                    else -> Sent.Failed(SocketError.Failed(reason(failure)))
                }
            }
        }
    }

    override suspend fun awaitWritable(): EmptyResult<SocketError> = readiness.awaitWritable()

    override fun finishSending(): EmptyResult<SocketError> =
        if (shutdown(fd, SHUT_WR) == 0) Ok(Unit) else Err(SocketError.Failed(reason(errno)))

    override fun close() {
        readiness.forget()
        closeFd(fd)
    }
}

/** What [call] answered, made again for as long as a signal interrupted it. */
private inline fun uninterrupted(call: () -> Long): Long {
    while (true) {
        val result = call()
        if (result >= 0 || errno != EINTR) return result
    }
}

/** The system's word for [errno], such as `Permission denied`. */
@OptIn(ExperimentalForeignApi::class)
internal fun reason(errno: Int): String = strerror(errno)?.toKString() ?: "errno $errno"

/** Where `sun_path` starts in a `sockaddr_un`, after its `sa_family_t`. */
private const val SUN_PATH_OFFSET = 2

/** Pinned in place of a control buffer by a send that carries no descriptors, which never reads it. */
private val NO_CONTROL = ByteArray(1)
