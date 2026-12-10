package com.fromwau.kern.socket

import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.socket.libc.kern_socket_accept
import com.fromwau.kern.socket.libc.kern_socket_open
import com.fromwau.kern.socket.libc.kern_socket_pair
import com.fromwau.kern.socket.libc.kern_socket_receive
import com.fromwau.kern.socket.libc.kern_socket_send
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
import kotlinx.cinterop.usePinned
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
import platform.posix.bind as bindFd
import platform.posix.close as closeFd
import platform.posix.connect as connectFd
import platform.posix.listen as listenFd

internal actual val unableToReach: NativeUnavailable? = null

internal actual val systemSocketCalls: SocketCalls = PosixSocketCalls

/** The socket calls through Kotlin/Native's bindings of libc and the wrappers in socket.def. */
@OptIn(ExperimentalForeignApi::class)
private object PosixSocketCalls : SocketCalls {
    override fun open(): Int = kern_socket_open().orMinusErrno()

    override fun pair(ends: IntArray): Int = memScoped {
        val both = allocArray<IntVar>(2)
        if (kern_socket_pair(both) != 0) return -errno
        ends[0] = both[0]
        ends[1] = both[1]
        0
    }

    override fun connect(
        fd: Int,
        pathBytes: ByteArray,
    ): Int = memScoped {
        val address = socketAddress(pathBytes)
        connectFd(fd, address.pointer, address.length).orMinusErrno()
    }

    override fun bind(
        fd: Int,
        pathBytes: ByteArray,
    ): Int = memScoped {
        val address = socketAddress(pathBytes)
        bindFd(fd, address.pointer, address.length).orMinusErrno()
    }

    override fun listen(fd: Int): Int = listenFd(fd, LISTEN_BACKLOG).orMinusErrno()

    override fun accept(fd: Int): Int = kern_socket_accept(fd).orMinusErrno()

    override fun shutdownOutput(fd: Int): Int = shutdown(fd, SHUT_WR).orMinusErrno()

    override fun duplicate(fd: Int): Int = fcntl(fd, F_DUPFD_CLOEXEC, 0).orMinusErrno()

    override fun close(fd: Int) {
        val _ = closeFd(fd)
    }

    override fun messages(): MessageCalls = PosixMessageCalls()
}

/** This answer, or minus the errno where it is negative. */
internal fun Int.orMinusErrno(): Int = if (this < 0) -errno else this

/** `recvmsg` and `sendmsg` straight into and out of the arrays given, pinned for the call. */
@OptIn(ExperimentalForeignApi::class)
private class PosixMessageCalls : MessageCalls {
    override var controlLength: Int = 0
        private set
    override var controlCut: Boolean = false
        private set

    override fun receive(
        fd: Int,
        into: ByteArray,
        length: Int,
        control: ByteArray,
    ): Long = memScoped {
        into.usePinned { data ->
            control.usePinned { room ->
                val buffer = alloc<iovec> {
                    iov_base = data.addressOf(0)
                    iov_len = length.convert()
                }
                val message = alloc<msghdr> {
                    msg_name = null
                    msg_namelen = 0u
                    msg_iov = buffer.ptr
                    msg_iovlen = 1u
                    msg_control = room.addressOf(0)
                    msg_controllen = control.size.convert()
                    msg_flags = 0
                }
                val count = kern_socket_receive(fd, message.ptr)
                if (count < 0) return -errno.toLong()
                controlLength = message.msg_controllen.toInt()
                controlCut = message.msg_flags and MSG_CTRUNC != 0
                count
            }
        }
    }

    override fun send(
        fd: Int,
        bytes: ByteArray,
        from: Int,
        length: Int,
        control: ByteArray?,
    ): Long = memScoped {
        bytes.usePinned { data ->
            (control ?: NO_CONTROL).usePinned { room ->
                val buffer = alloc<iovec> {
                    iov_base = data.addressOf(from)
                    iov_len = length.convert()
                }
                val message = alloc<msghdr> {
                    msg_iov = buffer.ptr
                    msg_iovlen = 1u
                    if (control != null) {
                        msg_control = room.addressOf(0)
                        msg_controllen = control.size.convert()
                    }
                }
                val sent = kern_socket_send(fd, message.ptr)
                if (sent < 0) -errno.toLong() else sent
            }
        }
    }
}

/** Pinned in place of a control buffer by a send that carries no descriptors, which never reads it. */
private val NO_CONTROL = ByteArray(1)

/** A socket address for `bind` and `connect`: [pointer], and its [length] in bytes. */
@OptIn(ExperimentalForeignApi::class)
private class SocketAddress(val pointer: CPointer<sockaddr>, val length: socklen_t)

/** A `sockaddr_un` naming [pathBytes], from [socketPathBytes], as long as the family and those bytes. */
@OptIn(ExperimentalForeignApi::class)
private fun MemScope.socketAddress(pathBytes: ByteArray): SocketAddress {
    val address = alloc<sockaddr_un>()
    address.sun_family = AF_UNIX.convert()
    pathBytes.forEachIndexed { index, byte -> address.sun_path[index] = byte }
    return SocketAddress(address.ptr.reinterpret(), (SUN_PATH_OFFSET + pathBytes.size).convert())
}
