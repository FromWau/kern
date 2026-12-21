package com.fromwau.kern.socket

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrElse
import kotlinx.coroutines.delay

/** Connects to the socket at [path]. */
internal suspend fun connectTo(
    path: Path,
    calls: SocketCalls = systemSocketCalls,
    poller: SharedPoller = com.fromwau.kern.socket.poller,
): Result<Connection, SocketError> {
    val pathBytes = socketPathBytes(path) ?: return Err(SocketError.PathTooLong(path))
    val fd = calls.open()
    if (fd < 0) return Err(SocketCall.Socket.failed(-fd))
    var connected = false
    try {
        while (true) {
            val answer = calls.connect(fd, pathBytes)
            if (answer >= 0) break
            when (val failure = failedConnect(-answer, path)) {
                FailedConnect.BacklogFull -> delay(BACKLOG_FULL_RETRY)
                is FailedConnect.GaveUp -> return Err(failure.error)
            }
        }
        connected = true
    } finally {
        if (!connected) calls.close(fd)
    }
    return calls.connection(fd, poller)
}

internal data class ConnectionPair(val one: Connection, val other: Connection)

/** Two sockets connected to each other, as `socketpair` makes them. */
internal fun connectedPair(
    calls: SocketCalls = systemSocketCalls,
    poller: SharedPoller = com.fromwau.kern.socket.poller,
): Result<ConnectionPair, SocketError> {
    val ends = IntArray(2)
    val paired = calls.pair(ends)
    if (paired < 0) return Err(SocketCall.SocketPair.failed(-paired))
    val one = calls.connection(ends[0], poller).getOrElse {
        calls.close(ends[1])
        return Err(it)
    }
    val other = calls.connection(ends[1], poller).getOrElse {
        one.close()
        return Err(it)
    }
    return Ok(ConnectionPair(one, other))
}

/** [fd] as a [Connection] waiting on [poller], or closed where the poller will not take it. */
internal fun SocketCalls.connection(
    fd: Int,
    poller: SharedPoller,
): Result<Connection, SocketError> {
    val readiness = poller.register(fd).getOrElse {
        close(fd)
        return Err(it)
    }
    return Ok(SystemConnection(fd, readiness, this))
}

/** A non-blocking socket [fd] read and written with `recvmsg` and `sendmsg` through [calls], waiting on [readiness]. */
internal class SystemConnection(
    private val fd: Int,
    private val readiness: SharedPoller.Readiness,
    private val calls: SocketCalls,
) : Connection {
    private val messages = calls.messages()

    // Reads run one at a time, so one control buffer serves them all.
    private val control = ByteArray(Rights.CAPACITY)

    override fun receive(
        into: ByteArray,
        fds: MutableList<OwnedFd>,
    ): Received {
        val length = minOf(into.size, RECEIVE_BYTES)
        val count = uninterrupted { messages.receive(fd, into, length, control) }
        if (count >= 0) Rights.decode(control, messages.controlLength).mapTo(fds, ::OwnedFd)
        return when {
            count > 0 -> Received.Bytes(count.toInt(), descriptorsDropped = messages.controlCut)
            count == 0L -> Received.HungUp
            else -> failedReceive(-count.toInt())
        }
    }

    override suspend fun awaitReadable(): EmptyResult<SocketError> = readiness.awaitReadable()

    override fun send(
        bytes: ByteArray,
        from: Int,
        fds: List<OwnedFd>,
    ): Sent {
        val length = minOf(bytes.size - from, SEND_BYTES)
        val rights = if (fds.isEmpty()) null else Rights.encode(fds.map(OwnedFd::number))
        val sent = uninterrupted { messages.send(fd, bytes, from, length, rights) }
        return if (sent >= 0) Sent.Bytes(sent.toInt()) else failedSend(-sent.toInt())
    }

    override suspend fun awaitWritable(): EmptyResult<SocketError> = readiness.awaitWritable()

    override fun finishSending(): EmptyResult<SocketError> {
        val answer = calls.shutdownOutput(fd)
        return if (answer < 0) Err(SocketCall.Shutdown.failed(-answer)) else Ok(Unit)
    }

    override fun close() {
        readiness.forget()
        calls.close(fd)
    }
}

/** [call]'s count or minus its errno, the call made again for as long as a signal interrupted it. */
private inline fun uninterrupted(call: () -> Long): Long {
    while (true) {
        val answer = call()
        if (answer >= 0 || !interrupted(-answer.toInt())) return answer
    }
}
