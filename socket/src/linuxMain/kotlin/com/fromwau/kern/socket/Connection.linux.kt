package com.fromwau.kern.socket

import com.fromwau.kern.host.NativeUnavailable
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
import kotlinx.cinterop.CPointer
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
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.delay
import platform.linux.sockaddr_un
import platform.posix.AF_UNIX
import platform.posix.F_DUPFD_CLOEXEC
import platform.posix.MSG_CTRUNC
import platform.posix.SHUT_WR
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.iovec
import platform.posix.msghdr
import platform.posix.shutdown
import platform.posix.sockaddr
import platform.posix.socklen_t
import platform.posix.close as closeFd
import platform.posix.connect as connectFd

internal actual val unableToReach: NativeUnavailable? = null

@OptIn(ExperimentalForeignApi::class)
internal actual suspend fun connectTo(path: String): Result<Connection, SocketError> {
    val fd = kern_socket_open()
    if (fd < 0) return Err(SocketCall.Socket.failed(errno))
    var connected = false
    try {
        while (true) {
            val answer = memScoped {
                val address = socketAddress(path)
                    ?: return Err(SocketError.PathTooLong(path))
                val connected = connectFd(fd, address.pointer, address.length)
                if (connected == 0) 0 else errno
            }
            if (answer == 0) break
            when (val failure = failedConnect(answer, path)) {
                FailedConnect.BacklogFull -> delay(BACKLOG_FULL_RETRY)
                is FailedConnect.GaveUp -> return Err(failure.error)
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
        if (kern_socket_pair(ends) != 0) return Err(SocketCall.SocketPair.failed(errno))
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
    return if (copy < 0) Err(SocketCall.Duplicate.failed(errno)) else Ok(copy)
}

/** A socket address for `bind` and `connect`: [pointer], and its [length] in bytes. */
@OptIn(ExperimentalForeignApi::class)
internal class SocketAddress(val pointer: CPointer<sockaddr>, val length: socklen_t)

/**
 * A `sockaddr_un` naming [path], as long as the family, the path and its NUL, or null where [path] does not fit in
 * one.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun MemScope.socketAddress(path: String): SocketAddress? {
    val bytes = path.encodeUtf8()
    val address = alloc<sockaddr_un>()
    if (bytes.size >= sizeOf<sockaddr_un>() - SUN_PATH_OFFSET) return null
    address.sun_family = AF_UNIX.convert()
    bytes.forEachIndexed { index, byte -> address.sun_path[index] = byte }
    address.sun_path[bytes.size] = 0
    return SocketAddress(address.ptr.reinterpret(), (SUN_PATH_OFFSET + bytes.size + 1).convert())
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
                    count > 0 -> Received.Bytes(count.toInt(), message.msg_flags and MSG_CTRUNC != 0)
                    count == 0L -> Received.HungUp
                    else -> failedReceive(errno)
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
                failedSend(errno)
            }
        }
    }

    override suspend fun awaitWritable(): EmptyResult<SocketError> = readiness.awaitWritable()

    override fun finishSending(): EmptyResult<SocketError> =
        if (shutdown(fd, SHUT_WR) == 0) Ok(Unit) else Err(SocketCall.Shutdown.failed(errno))

    override fun close() {
        readiness.forget()
        closeFd(fd)
    }
}

/** What [call] answered, made again for as long as a signal interrupted it. */
private inline fun uninterrupted(call: () -> Long): Long {
    while (true) {
        val result = call()
        if (result >= 0 || !interrupted(errno)) return result
    }
}

/** Where `sun_path` starts in a `sockaddr_un`, after its `sa_family_t`. */
private const val SUN_PATH_OFFSET = 2

/** Pinned in place of a control buffer by a send that carries no descriptors, which never reads it. */
private val NO_CONTROL = ByteArray(1)
