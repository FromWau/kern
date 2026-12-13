package com.fromwau.kern.socket

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.linuxNumber
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** What a [UnixSocket]'s reads answer for each thing a receive can find, over [ScriptedConnection]. */
class ReceiveTest {
    @Test
    fun `a receive whose descriptors the system dropped fails that read and keeps its bytes for the next`() =
        runBlocking<Unit> {
            val socket = UnixSocket(ScriptedConnection(Arrived(byteArrayOf(7, 8), descriptorsDropped = true)))

            assertEquals(Err(SocketError.DescriptorsDropped), socket.readExactly(1))
            assertContentEquals(byteArrayOf(7, 8), (socket.readExactly(2) as Ok).value)
        }

    @Test
    fun `a receive that fails for a reason other than a reset ends readToEnd with that failure`() = runBlocking<Unit> {
        val failed = SocketError.Failed(SocketCall.Receive, SystemCause.NoResources, Errno.ENOMEM.linuxNumber)
        val socket = UnixSocket(ScriptedConnection(Arrived(byteArrayOf(1)), Received.Failed(failed)))

        assertEquals(Err(failed), socket.readToEnd())
    }

    @Test
    fun `a receive cut by a reset is the end of the stream`() = runBlocking<Unit> {
        val socket = UnixSocket(
            ScriptedConnection(Arrived(byteArrayOf(1)), failedReceive(Errno.ECONNRESET.linuxNumber)),
        )

        assertContentEquals(byteArrayOf(1), (socket.readToEnd() as Ok).value)
    }
}

/** Bytes a [ScriptedConnection] hands out, and whether the system dropped descriptors sent with them. */
private class Arrived(val bytes: ByteArray, val descriptorsDropped: Boolean = false)

/** A connection whose receives answer [script] in turn, then a hang-up. */
private class ScriptedConnection(vararg script: Any) : Connection {
    private val next = ArrayDeque(script.toList())

    override fun receive(
        into: ByteArray,
        fds: MutableList<OwnedFd>,
    ): Received = when (val step = next.removeFirstOrNull()) {
        null -> Received.HungUp
        is Arrived -> {
            step.bytes.copyInto(into)
            Received.Bytes(step.bytes.size, step.descriptorsDropped)
        }
        else -> step as Received
    }

    override suspend fun awaitReadable(): EmptyResult<SocketError> = Ok(Unit)

    override fun send(
        bytes: ByteArray,
        from: Int,
        fds: List<OwnedFd>,
    ): Sent = Sent.Bytes(bytes.size - from)

    override suspend fun awaitWritable(): EmptyResult<SocketError> = Ok(Unit)

    override fun finishSending(): EmptyResult<SocketError> = Ok(Unit)

    override fun close() {}
}
