package com.fromwau.kern.socket

import com.fromwau.kern.ffm.AF_UNIX
import com.fromwau.kern.ffm.CapturedErrno
import com.fromwau.kern.ffm.DescriptorFlag
import com.fromwau.kern.ffm.FcntlCommand
import com.fromwau.kern.ffm.LINUX_MSG_CMSG_CLOEXEC
import com.fromwau.kern.ffm.MessageFlag
import com.fromwau.kern.ffm.SocketType
import com.fromwau.kern.host.LinuxCpu
import com.fromwau.kern.host.currentLinuxCpu
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_SHORT

/**
 * The libc socket, epoll and eventfd calls behind the JVM's [UnixSocket], which has to reach the descriptor itself:
 * the JDK neither passes descriptors nor hands its own out.
 *
 * Each call that can fail takes a [Call], where the errno it set is kept.
 */
internal object LibC {
    private val socket = Downcall.SOCKET.bind()
    private val socketpair = Downcall.SOCKETPAIR.bind()
    private val connect = Downcall.CONNECT.bind()
    private val bind = Downcall.BIND.bind()
    private val listen = Downcall.LISTEN.bind()
    private val accept4 = Downcall.ACCEPT4.bind()
    private val recvmsg = Downcall.RECVMSG.bind()
    private val sendmsg = Downcall.SENDMSG.bind()
    private val shutdown = Downcall.SHUTDOWN.bind()
    private val fcntl = Downcall.FCNTL.bind()
    private val close = Downcall.CLOSE.bind()
    private val write = Downcall.WRITE.bind()
    private val eventfd = Downcall.EVENTFD.bind()
    private val epollCreate1 = Downcall.EPOLL_CREATE1.bind()
    private val epollCtl = Downcall.EPOLL_CTL.bind()
    private val epollWait = Downcall.EPOLL_WAIT.bind()

    /** Room for one call's errno, kept by whoever makes calls one at a time. */
    class Call(arena: Arena) {
        val state: MemorySegment = CapturedErrno.allocate(arena)
        val errno: Int get() = CapturedErrno.of(state)
    }

    fun socket(call: Call): Int = socket.invoke(call.state, AF_UNIX, STREAM, 0) as Int

    /** Fills [ends], room for two ints, with a connected pair. */
    fun socketPair(
        call: Call,
        ends: MemorySegment,
    ): Int = socketpair.invoke(call.state, AF_UNIX, STREAM, 0, ends) as Int

    /** A `sockaddr_un` naming [pathBytes], from [socketPathBytes], as long as the family and those bytes. */
    fun address(
        arena: Arena,
        pathBytes: ByteArray,
    ): MemorySegment {
        val address = arena.allocate(SUN_PATH_OFFSET.toLong() + pathBytes.size)
        address.set(JAVA_SHORT, 0, AF_UNIX.toShort())
        MemorySegment.copy(pathBytes, 0, address, JAVA_BYTE, SUN_PATH_OFFSET.toLong(), pathBytes.size)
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
    ): Int = fcntl.invoke(call.state, fd, FcntlCommand.DUPFD_CLOEXEC.code, 0) as Int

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

    /** `struct epoll_event` as 64-bit Linux lays it out. */
    object Layout {
        // x86-64 packs epoll_event, so its 64-bit data follows the 32-bit events directly; every other ABI aligns it.
        private val packed = currentLinuxCpu == LinuxCpu.X86_64
        val EPOLL_EVENT_BYTES: Long = if (packed) 12 else 16
        val EPOLL_DATA: Long = if (packed) 4 else 8
    }

    private val NONBLOCK = DescriptorFlag.NONBLOCK.bit
    private val CLOEXEC = DescriptorFlag.CLOEXEC.bit
    private val STREAM = SocketType.STREAM.code or NONBLOCK or CLOEXEC
    private val RECEIVE_FLAGS = MessageFlag.DONTWAIT.bit or LINUX_MSG_CMSG_CLOEXEC
    private val SEND_FLAGS = MessageFlag.DONTWAIT.bit or MessageFlag.NOSIGNAL.bit
    private const val SHUT_WR = 1
}
