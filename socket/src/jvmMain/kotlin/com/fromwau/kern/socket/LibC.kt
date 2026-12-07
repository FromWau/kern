package com.fromwau.kern.socket

import com.fromwau.kern.host.LinuxCpu
import com.fromwau.kern.host.currentLinuxCpu
import com.fromwau.kern.text.encodeUtf8
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.foreign.ValueLayout.JAVA_SHORT
import java.lang.invoke.MethodHandle

/**
 * The libc socket, epoll and eventfd calls behind the JVM's [UnixSocket], which has to reach the descriptor itself:
 * the JDK neither passes descriptors nor hands its own out.
 *
 * Each call that can fail takes a [Call], where the errno it set is kept.
 */
internal object LibC {
    private val linker = Linker.nativeLinker()
    private val callState = Linker.Option.captureStateLayout()
    private val errnoOffset = callState.byteOffset(MemoryLayout.PathElement.groupElement(ERRNO))

    private fun downcall(
        name: String,
        descriptor: FunctionDescriptor,
        vararg options: Linker.Option = arrayOf(Linker.Option.captureCallState(ERRNO)),
    ): MethodHandle = linker.downcallHandle(linker.defaultLookup().find(name).orElseThrow(), descriptor, *options)

    private val socket = downcall("socket", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT))
    private val socketpair = downcall(
        "socketpair",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS),
    )
    private val connect = downcall("connect", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT))
    private val bind = downcall("bind", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT))
    private val listen = downcall("listen", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT))
    private val accept4 = downcall("accept4", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, ADDRESS, JAVA_INT))
    private val recvmsg = downcall("recvmsg", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_INT))
    private val sendmsg = downcall("sendmsg", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_INT))
    private val shutdown = downcall("shutdown", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT))
    private val fcntl = downcall(
        "fcntl",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT),
        Linker.Option.firstVariadicArg(2),
        Linker.Option.captureCallState(ERRNO),
    )
    private val close = downcall("close", FunctionDescriptor.of(JAVA_INT, JAVA_INT), options = emptyArray())
    private val write = downcall("write", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG))
    private val eventfd = downcall("eventfd", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT))
    private val epollCreate1 = downcall("epoll_create1", FunctionDescriptor.of(JAVA_INT, JAVA_INT))
    private val epollCtl = downcall("epoll_ctl", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS))
    private val epollWait =
        downcall("epoll_wait", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT))
    private val strerror = downcall("strerror", FunctionDescriptor.of(ADDRESS, JAVA_INT), options = emptyArray())

    /** Room for one call's errno, kept by whoever makes calls one at a time. */
    class Call(arena: Arena) {
        val state: MemorySegment = arena.allocate(callState)
        val errno: Int get() = state.get(JAVA_INT, errnoOffset)
    }

    fun socket(call: Call): Int = socket.invoke(call.state, AF_UNIX, STREAM, 0) as Int

    /** Fills [ends], room for two ints, with a connected pair. */
    fun socketPair(
        call: Call,
        ends: MemorySegment,
    ): Int = socketpair.invoke(call.state, AF_UNIX, STREAM, 0, ends) as Int

    /** A `sockaddr_un` naming [path], or null where [path] does not fit in one. */
    fun address(
        arena: Arena,
        path: String,
    ): MemorySegment? {
        val bytes = path.encodeUtf8()
        if (bytes.size >= SUN_PATH_BYTES) return null
        val address = arena.allocate(SOCKADDR_UN_BYTES)
        address.set(JAVA_SHORT, 0, AF_UNIX.toShort())
        MemorySegment.copy(bytes, 0, address, JAVA_BYTE, SUN_PATH_OFFSET, bytes.size)
        return address
    }

    fun connect(
        call: Call,
        fd: Int,
        address: MemorySegment,
    ): Int = connect.invoke(call.state, fd, address, address.byteSize().toInt()) as Int

    fun bind(
        call: Call,
        fd: Int,
        address: MemorySegment,
    ): Int = bind.invoke(call.state, fd, address, address.byteSize().toInt()) as Int

    fun listen(
        call: Call,
        fd: Int,
    ): Int = listen.invoke(call.state, fd, LISTEN_BACKLOG) as Int

    fun accept(
        call: Call,
        fd: Int,
    ): Int = accept4.invoke(call.state, fd, MemorySegment.NULL, MemorySegment.NULL, NONBLOCK or CLOEXEC) as Int

    fun recvmsg(
        call: Call,
        fd: Int,
        message: MemorySegment,
    ): Long = recvmsg.invoke(call.state, fd, message, RECEIVE_FLAGS) as Long

    fun sendmsg(
        call: Call,
        fd: Int,
        message: MemorySegment,
    ): Long = sendmsg.invoke(call.state, fd, message, SEND_FLAGS) as Long

    fun shutdownOutput(
        call: Call,
        fd: Int,
    ): Int = shutdown.invoke(call.state, fd, SHUT_WR) as Int

    /** A copy of [fd] closed on exec, numbered as low as is free. */
    fun duplicate(
        call: Call,
        fd: Int,
    ): Int = fcntl.invoke(call.state, fd, F_DUPFD_CLOEXEC, 0) as Int

    fun close(fd: Int) {
        val _ = close.invoke(fd) as Int
    }

    fun eventfd(call: Call): Int = eventfd.invoke(call.state, 0, NONBLOCK or CLOEXEC) as Int

    /** Adds one to the eventfd [fd]'s counter, which makes it readable. */
    fun signal(
        call: Call,
        fd: Int,
        one: MemorySegment,
    ): Long = write.invoke(call.state, fd, one, Long.SIZE_BYTES.toLong()) as Long

    fun epollCreate(call: Call): Int = epollCreate1.invoke(call.state, CLOEXEC) as Int

    fun epollCtl(
        call: Call,
        epoll: Int,
        operation: EpollControl,
        fd: Int,
        event: MemorySegment,
    ): Int = epollCtl.invoke(call.state, epoll, operation.code, fd, event) as Int

    /** Waits for no longer than it takes something to happen. */
    fun epollWait(
        call: Call,
        epoll: Int,
        events: MemorySegment,
        capacity: Int,
    ): Int = epollWait.invoke(call.state, epoll, events, capacity, -1) as Int

    /** The system's word for [errno], such as `Permission denied`. */
    fun reason(errno: Int): String =
        (strerror.invoke(errno) as MemorySegment).reinterpret(Long.MAX_VALUE).getString(0)

    fun reason(errno: Errno): String = reason(errno.number)

    /** `struct msghdr`, `struct iovec` and `struct epoll_event` as 64-bit Linux lays them out. */
    object Layout {
        val MSGHDR = MemoryLayout.structLayout(
            ADDRESS.withName("msg_name"),
            JAVA_INT.withName("msg_namelen"),
            MemoryLayout.paddingLayout(4),
            ADDRESS.withName("msg_iov"),
            JAVA_LONG.withName("msg_iovlen"),
            ADDRESS.withName("msg_control"),
            JAVA_LONG.withName("msg_controllen"),
            JAVA_INT.withName("msg_flags"),
            MemoryLayout.paddingLayout(4),
        )
        val MSG_IOV: Long = MSGHDR.offsetOf("msg_iov")
        val MSG_IOVLEN: Long = MSGHDR.offsetOf("msg_iovlen")
        val MSG_CONTROL: Long = MSGHDR.offsetOf("msg_control")
        val MSG_CONTROLLEN: Long = MSGHDR.offsetOf("msg_controllen")

        val IOVEC = MemoryLayout.structLayout(ADDRESS.withName("iov_base"), JAVA_LONG.withName("iov_len"))
        val IOV_LEN: Long = IOVEC.offsetOf("iov_len")

        // x86-64 packs epoll_event, so its 64-bit data follows the 32-bit events directly; every other ABI aligns it.
        private val packed = currentLinuxCpu == LinuxCpu.X86_64
        val EPOLL_EVENT_BYTES: Long = if (packed) 12 else 16
        val EPOLL_DATA: Long = if (packed) 4 else 8

        private fun MemoryLayout.offsetOf(name: String): Long = byteOffset(MemoryLayout.PathElement.groupElement(name))
    }

    private const val ERRNO = "errno"
    private const val AF_UNIX = 1
    private const val SOCK_STREAM = 1
    private val NONBLOCK = DescriptorFlag.NONBLOCK.bit
    private val CLOEXEC = DescriptorFlag.CLOEXEC.bit
    private val STREAM = SOCK_STREAM or NONBLOCK or CLOEXEC
    private val RECEIVE_FLAGS = MessageFlag.DONTWAIT.bit or MessageFlag.CMSG_CLOEXEC.bit
    private val SEND_FLAGS = MessageFlag.DONTWAIT.bit or MessageFlag.NOSIGNAL.bit
    private const val SHUT_WR = 1
    private const val F_DUPFD_CLOEXEC = 1030
    private const val SUN_PATH_OFFSET = 2L
    private const val SUN_PATH_BYTES = 108
    private const val SOCKADDR_UN_BYTES = SUN_PATH_OFFSET + SUN_PATH_BYTES
}

/** The flags a new descriptor gets: `SOCK_*`, `EFD_*` and `EPOLL_CLOEXEC` share these values. */
internal enum class DescriptorFlag(val bit: Int) {
    NONBLOCK(0x800),
    CLOEXEC(0x80000),
}

/** The `MSG_*` flags of `recvmsg` and `sendmsg`. */
internal enum class MessageFlag(val bit: Int) {
    DONTWAIT(0x40),
    NOSIGNAL(0x4000),
    CMSG_CLOEXEC(0x40000000),
}

/** The errno values the JVM's sockets decide on, by their Linux numbers. */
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

/** What `epoll_ctl` is asked to do. */
internal enum class EpollControl(val code: Int) {
    ADD(1),
    DEL(2),
    MOD(3),
}

/** The `epoll_event` bits the poller asks for and reads back. */
internal enum class EpollFlag(val bit: Int) {
    IN(0x1),
    OUT(0x4),
    ERR(0x8),
    HUP(0x10),
    RDHUP(0x2000),
    ONESHOT(1 shl 30),
    ;

    fun isIn(events: Int): Boolean = events and bit != 0
}
