package com.fromwau.kern.socket

import com.fromwau.kern.ffm.MessageFlag
import com.fromwau.kern.ffm.SocketMessage
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG

internal actual val systemSocketCalls: SocketCalls = FfmSocketCalls

/**
 * The socket calls through the JDK's foreign function API, each in a confined arena of its own: a connect or accept
 * loop suspends between calls and may go on on another thread.
 */
private object FfmSocketCalls : SocketCalls {
    override fun open(): Int = withCall { call -> LibC.socket(call).orMinusErrno(call) }

    override fun pair(ends: IntArray): Int = Arena.ofConfined().use { arena ->
        val call = LibC.Call(arena)
        val both = arena.allocate(JAVA_INT, 2)
        if (LibC.socketPair(call, both) != 0) return -call.errno
        ends[0] = both.getAtIndex(JAVA_INT, 0)
        ends[1] = both.getAtIndex(JAVA_INT, 1)
        0
    }

    override fun connect(
        fd: Int,
        pathBytes: ByteArray,
    ): Int = Arena.ofConfined().use { arena ->
        val call = LibC.Call(arena)
        LibC.connect(call, fd, LibC.address(arena, pathBytes)).orMinusErrno(call)
    }

    override fun bind(
        fd: Int,
        pathBytes: ByteArray,
    ): Int = Arena.ofConfined().use { arena ->
        val call = LibC.Call(arena)
        LibC.bind(call, fd, LibC.address(arena, pathBytes)).orMinusErrno(call)
    }

    override fun listen(fd: Int): Int = withCall { call -> LibC.listen(call, fd).orMinusErrno(call) }

    override fun accept(fd: Int): Int = withCall { call -> LibC.accept(call, fd).orMinusErrno(call) }

    override fun shutdownOutput(fd: Int): Int = withCall { call -> LibC.shutdownOutput(call, fd).orMinusErrno(call) }

    override fun duplicate(fd: Int): Int = withCall { call -> LibC.duplicate(call, fd).orMinusErrno(call) }

    override fun close(fd: Int) {
        LibC.close(fd)
    }

    override fun messages(): MessageCalls = FfmMessageCalls()
}

/** What [body] answers, given a [LibC.Call] of its own. */
internal inline fun withCall(body: (LibC.Call) -> Int): Int = Arena.ofConfined().use { body(LibC.Call(it)) }

/** This answer, or minus the errno [call] left where it is negative. */
internal fun Int.orMinusErrno(call: LibC.Call): Int = if (this < 0) -call.errno else this

/**
 * `recvmsg` and `sendmsg` through FFM, copying through buffers of their own.
 *
 * Each direction keeps one set of buffers for its calls, since they run one at a time.
 */
private class FfmMessageCalls : MessageCalls {
    // Freed with this object: native memory a close would free could still be in a call on another thread.
    private val arena = Arena.ofAuto()
    private val incoming = Side(arena)
    private val outgoing = Side(arena)
    private val inbox = arena.allocate(RECEIVE_BYTES.toLong())
    private val outbox = arena.allocate(SEND_BYTES.toLong())

    override var controlLength: Int = 0
        private set
    override var controlCut: Boolean = false
        private set

    override fun receive(
        fd: Int,
        into: ByteArray,
        length: Int,
        control: ByteArray,
    ): Long {
        incoming.point(inbox, length.toLong(), incoming.control, Rights.CAPACITY.toLong())
        val count = LibC.recvmsg(incoming.call, fd, incoming.message)
        if (count < 0) return -incoming.call.errno.toLong()
        MemorySegment.copy(inbox, JAVA_BYTE, 0, into, 0, count.toInt())
        controlLength = incoming.message.get(JAVA_LONG, SocketMessage.MSG_CONTROLLEN).toInt()
        MemorySegment.copy(incoming.control, JAVA_BYTE, 0, control, 0, controlLength)
        controlCut = incoming.message.get(JAVA_INT, SocketMessage.MSG_FLAGS) and MessageFlag.CTRUNC.bit != 0
        return count
    }

    override fun send(
        fd: Int,
        bytes: ByteArray,
        from: Int,
        length: Int,
        control: ByteArray?,
    ): Long {
        MemorySegment.copy(bytes, from, outbox, JAVA_BYTE, 0, length)
        if (control == null) {
            outgoing.point(outbox, length.toLong(), MemorySegment.NULL, 0)
        } else {
            MemorySegment.copy(control, 0, outgoing.control, JAVA_BYTE, 0, control.size)
            outgoing.point(outbox, length.toLong(), outgoing.control, control.size.toLong())
        }
        val sent = LibC.sendmsg(outgoing.call, fd, outgoing.message)
        return if (sent < 0) -outgoing.call.errno.toLong() else sent
    }

    /** One direction's `msghdr`, `iovec`, control buffer and errno. */
    private class Side(arena: Arena) {
        val call = LibC.Call(arena)
        val message: MemorySegment = arena.allocate(SocketMessage.MSGHDR)
        val control: MemorySegment = arena.allocate(Rights.CAPACITY.toLong())
        private val buffer = arena.allocate(SocketMessage.IOVEC)

        /** Fills the message in afresh, since `recvmsg` writes back into it. */
        fun point(
            data: MemorySegment,
            length: Long,
            control: MemorySegment,
            controlLength: Long,
        ) {
            buffer.set(ADDRESS, SocketMessage.IOV_BASE, data)
            buffer.set(JAVA_LONG, SocketMessage.IOV_LEN, length)
            message.fill(0)
            message.set(ADDRESS, SocketMessage.MSG_IOV, buffer)
            message.set(JAVA_LONG, SocketMessage.MSG_IOVLEN, 1)
            message.set(ADDRESS, SocketMessage.MSG_CONTROL, control)
            message.set(JAVA_LONG, SocketMessage.MSG_CONTROLLEN, controlLength)
        }
    }
}
