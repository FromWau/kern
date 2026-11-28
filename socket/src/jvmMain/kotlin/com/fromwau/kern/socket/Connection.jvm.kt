package com.fromwau.kern.socket

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrElse
import kotlinx.coroutines.delay
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG

internal actual suspend fun connectTo(path: String): Result<Connection, SocketError> {
    unableToReach?.let { return Err(SocketError.Unsupported(it)) }
    // Not confined: a connect that waits may go on on another thread.
    val arena = Arena.ofAuto()
    val call = LibC.Call(arena)
    val address = LibC.address(arena, path) ?: return Err(SocketError.Failed(LibC.reason(Errno.ENAMETOOLONG)))
    val fd = LibC.socket(call)
    if (fd < 0) return Err(SocketError.Failed(LibC.reason(call.errno)))
    var connected = false
    try {
        while (LibC.connect(call, fd, address) != 0) {
            when (Errno.fromOrNull(call.errno)) {
                // The listener's backlog is full, which a Unix socket waits out only by asking again.
                Errno.EAGAIN -> delay(BACKLOG_FULL_RETRY)
                Errno.ECONNREFUSED -> return Err(SocketError.Refused(path))
                Errno.ENOENT -> return Err(SocketError.NotFound(path))
                else -> return Err(SocketError.Failed(LibC.reason(call.errno)))
            }
        }
        connected = true
    } finally {
        if (!connected) LibC.close(fd)
    }
    return ffmConnection(fd)
}

internal actual fun connectedPair(): Result<Pair<Connection, Connection>, SocketError> {
    unableToReach?.let { return Err(SocketError.Unsupported(it)) }
    val (first, second) = Arena.ofConfined().use { arena ->
        val call = LibC.Call(arena)
        val ends = arena.allocate(JAVA_INT, 2)
        if (LibC.socketPair(call, ends) != 0) return Err(SocketError.Failed(LibC.reason(call.errno)))
        ends.getAtIndex(JAVA_INT, 0) to ends.getAtIndex(JAVA_INT, 1)
    }
    val one = ffmConnection(first).getOrElse {
        LibC.close(second)
        return Err(it)
    }
    val other = ffmConnection(second).getOrElse {
        one.close()
        return Err(it)
    }
    return Ok(one to other)
}

internal actual fun closeDescriptor(number: Int) {
    // Without libc there is no descriptor of this module's to close.
    if (unableToReach == null) LibC.close(number)
}

internal actual fun duplicateDescriptor(number: Int): Result<Int, SocketError> {
    unableToReach?.let { return Err(SocketError.Unsupported(it)) }
    return Arena.ofConfined().use { arena ->
        val call = LibC.Call(arena)
        val copy = LibC.duplicate(call, number)
        if (copy < 0) Err(SocketError.Failed(LibC.reason(call.errno))) else Ok(copy)
    }
}

/** [fd] as a [Connection] waiting on the shared poller, or closed where the poller will not take it. */
internal fun ffmConnection(fd: Int): Result<Connection, SocketError> {
    val readiness = poller.register(fd).getOrElse {
        LibC.close(fd)
        return Err(it)
    }
    return Ok(FfmConnection(fd, readiness))
}

/**
 * A non-blocking socket [fd] read and written with `recvmsg` and `sendmsg`, waiting on its [readiness].
 *
 * Reads run one at a time, and so do writes, so each side keeps one set of buffers for its calls.
 */
private class FfmConnection(
    private val fd: Int,
    private val readiness: SharedPoller.Readiness,
) : Connection {
    // Freed with this object: native memory a close would free could still be in a call on another thread.
    private val arena = Arena.ofAuto()
    private val incoming = Side(arena)
    private val outgoing = Side(arena)
    private val inbox = arena.allocate(RECEIVE_BYTES.toLong())
    private val outbox = arena.allocate(SEND_BYTES.toLong())

    override fun receive(
        into: ByteArray,
        fds: MutableList<OwnedFd>,
    ): Received {
        val room = minOf(into.size, RECEIVE_BYTES)
        val count = incoming.uninterrupted {
            point(inbox, room.toLong(), incoming.control, Rights.CAPACITY.toLong())
            LibC.recvmsg(call, fd, message)
        }
        if (count >= 0) incoming.receivedFds().mapTo(fds, ::OwnedFd)
        return when {
            count > 0 -> {
                MemorySegment.copy(inbox, JAVA_BYTE, 0, into, 0, count.toInt())
                Received.Bytes(count.toInt())
            }

            count == 0L -> Received.HungUp
            incoming.call.errno == Errno.EAGAIN.number -> Received.NothingYet
            else -> Received.HungUp
        }
    }

    override suspend fun awaitReadable(): EmptyResult<SocketError> = readiness.awaitReadable()

    override fun send(
        bytes: ByteArray,
        from: Int,
        fds: List<OwnedFd>,
    ): Sent {
        val length = minOf(bytes.size - from, SEND_BYTES)
        MemorySegment.copy(bytes, from, outbox, JAVA_BYTE, 0, length)
        val rights = if (fds.isEmpty()) null else Rights.encode(fds.map(OwnedFd::number))
        rights?.let { MemorySegment.copy(it, 0, outgoing.control, JAVA_BYTE, 0, it.size) }
        val sent = outgoing.uninterrupted {
            if (rights == null) {
                point(outbox, length.toLong(), MemorySegment.NULL, 0)
            } else {
                point(outbox, length.toLong(), control, rights.size.toLong())
            }
            LibC.sendmsg(call, fd, message)
        }
        if (sent >= 0) return Sent.Bytes(sent.toInt())
        return when (Errno.fromOrNull(outgoing.call.errno)) {
            Errno.EAGAIN -> Sent.NothingYet
            Errno.EPIPE, Errno.ECONNRESET -> Sent.Failed(SocketError.Closed)
            else -> Sent.Failed(SocketError.Failed(LibC.reason(outgoing.call.errno)))
        }
    }

    override suspend fun awaitWritable(): EmptyResult<SocketError> = readiness.awaitWritable()

    override fun finishSending(): EmptyResult<SocketError> =
        if (LibC.shutdownOutput(outgoing.call, fd) == 0) {
            Ok(Unit)
        } else {
            Err(SocketError.Failed(LibC.reason(outgoing.call.errno)))
        }

    override fun close() {
        readiness.forget()
        LibC.close(fd)
    }

    /** One direction's `msghdr`, `iovec`, control buffer and errno. */
    private class Side(arena: Arena) {
        val call = LibC.Call(arena)
        val message: MemorySegment = arena.allocate(LibC.Layout.MSGHDR)
        val control: MemorySegment = arena.allocate(Rights.CAPACITY.toLong())
        private val buffer = arena.allocate(LibC.Layout.IOVEC)

        /** Fills the message in afresh, since `recvmsg` writes back into it. */
        fun point(
            data: MemorySegment,
            length: Long,
            control: MemorySegment,
            controlLength: Long,
        ) {
            buffer.set(ADDRESS, 0, data)
            buffer.set(JAVA_LONG, LibC.Layout.IOV_LEN, length)
            message.fill(0)
            message.set(ADDRESS, LibC.Layout.MSG_IOV, buffer)
            message.set(JAVA_LONG, LibC.Layout.MSG_IOVLEN, 1)
            message.set(ADDRESS, LibC.Layout.MSG_CONTROL, control)
            message.set(JAVA_LONG, LibC.Layout.MSG_CONTROLLEN, controlLength)
        }

        /** The descriptors the last `recvmsg` brought. */
        fun receivedFds(): List<Int> {
            val length = message.get(JAVA_LONG, LibC.Layout.MSG_CONTROLLEN).toInt()
            if (length == 0) return emptyList()
            return Rights.decode(control.asSlice(0, length.toLong()).toArray(JAVA_BYTE), length)
        }

        /** What [attempt] answered, made again for as long as a signal interrupted it. */
        inline fun uninterrupted(attempt: Side.() -> Long): Long {
            while (true) {
                val result = attempt()
                if (result >= 0 || call.errno != Errno.EINTR.number) return result
            }
        }
    }
}
