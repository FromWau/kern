package com.fromwau.kern.socket

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.assertSuccess
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Descriptors sent beside the bytes of a [UnixSocket]. */
class FdPassingTest {
    private val opened = mutableListOf<AutoCloseable>()

    @AfterTest
    fun tearDown() {
        opened.forEach { it.close() }
    }

    @Test
    fun `a pipe end sent beside a byte arrives as a descriptor that writes into the same pipe`() =
        runBlocking<Unit> {
            (val client, val peer) = connectedPair()
            (val readEnd, val writeEnd) = openedPipe()

            client.write(byteArrayOf(1), listOf(writeEnd)).assertSuccess()
            withTimeout(SETTLE) { peer.readExactly(1) }.assertSuccess()
            val received = peer.takeReceivedFds(1).single().also(opened::add)
            received.writeAll("through".encodeToByteArray())

            assertContentEquals("through".encodeToByteArray(), readEnd.readExactly(7))
        }

    @Test
    fun `descriptors come out oldest first and no more than were asked for or arrived`() = runBlocking<Unit> {
        (val client, val peer) = connectedPair()
        val first = openedPipe()
        val second = openedPipe()

        client.write(byteArrayOf(1), listOf(first.writeEnd)).assertSuccess()
        client.write(byteArrayOf(2), listOf(second.writeEnd)).assertSuccess()
        withTimeout(SETTLE) { peer.readExactly(2) }.assertSuccess()
        val one = peer.takeReceivedFds(1).also(opened::addAll)
        val rest = peer.takeReceivedFds(5).also(opened::addAll)

        assertEquals(listOf(openFileOf(first.writeEnd.number)), one.map { openFileOf(it.number) })
        assertEquals(listOf(openFileOf(second.writeEnd.number)), rest.map { openFileOf(it.number) })
    }

    @Test
    fun `descriptors nobody took are closed with the socket they arrived on`() = runBlocking<Unit> {
        (val client, val peer) = connectedPair()
        val writeEnd = openedPipe().writeEnd
        val file = assertNotNull(openFileOf(writeEnd.number))
        val pipeEnds = descriptorsOpenOn(file)

        client.write(byteArrayOf(1), listOf(writeEnd, writeEnd)).assertSuccess()
        withTimeout(SETTLE) { peer.readExactly(1) }.assertSuccess()
        assertEquals(pipeEnds + 2, descriptorsOpenOn(file))
        peer.close()

        assertEquals(pipeEnds, descriptorsOpenOn(file))
    }

    @Test
    fun `a received descriptor is closed on exec`() = runBlocking<Unit> {
        (val client, val peer) = connectedPair()
        val writeEnd = openedPipe().writeEnd

        client.write(byteArrayOf(1), listOf(writeEnd)).assertSuccess()
        withTimeout(SETTLE) { peer.readExactly(1) }.assertSuccess()
        val received = peer.takeReceivedFds(1).single().also(opened::add)

        assertTrue(isCloseOnExec(received.number))
    }

    @Test
    fun `the most descriptors one message carries all arrive`() = runBlocking<Unit> {
        (val client, val peer) = connectedPair()
        val writeEnd = openedPipe().writeEnd

        client.write(byteArrayOf(1), List(MAX_FDS) { writeEnd }).assertSuccess()
        withTimeout(SETTLE) { peer.readExactly(1) }.assertSuccess()

        assertEquals(MAX_FDS, peer.takeReceivedFds(MAX_FDS + 1).also(opened::addAll).size)
    }

    @Test
    fun `more descriptors than one message carries are refused and the socket goes on`() = runBlocking<Unit> {
        (val client, val peer) = connectedPair()
        val writeEnd = openedPipe().writeEnd

        assertEquals(
            Err(SocketError.TooManyFds(MAX_FDS + 1)),
            client.write(byteArrayOf(1), List(MAX_FDS + 1) { writeEnd }),
        )
        client.write(byteArrayOf(2)).assertSuccess()
        assertContentEquals(byteArrayOf(2), withTimeout(SETTLE) { peer.readExactly(1) }.assertSuccess())
    }

    @Test
    fun `descriptors without a byte to carry them are refused`() = runBlocking<Unit> {
        val client = connectedPair().client
        val writeEnd = openedPipe().writeEnd

        val written = withTimeout(SETTLE) { client.write(ByteArray(0), listOf(writeEnd)) }

        assertEquals(Err(SocketError.FdsWithoutBytes), written)
    }

    @Test
    fun `taking a negative count of descriptors takes none`() = runBlocking<Unit> {
        (val client, val peer) = connectedPair()
        val writeEnd = openedPipe().writeEnd
        client.write(byteArrayOf(1), listOf(writeEnd)).assertSuccess()
        withTimeout(SETTLE) { peer.readExactly(1) }.assertSuccess()

        assertEquals(emptyList(), peer.takeReceivedFds(-1))
        assertEquals(1, peer.takeReceivedFds(1).also(opened::addAll).size)
    }

    @Test
    fun `a write closed while its descriptors wait their turn sends nothing`() = runBlocking<Unit> {
        (val client, val peer) = connectedPair()
        val writeEnd = openedPipe().writeEnd
        // More than the system holds, so what follows waits in the queue behind it.
        client.write(ByteArray(QUEUED_BYTES)).assertSuccess()
        val withFds = async { client.write(byteArrayOf(1), listOf(writeEnd)) }
        delay(WAITING)

        client.close()

        assertEquals(Err(SocketError.Closed), withTimeout(SETTLE) { withFds.await() })
        assertEquals(QUEUED_BYTES, withTimeout(SETTLE) { peer.readExactly(QUEUED_BYTES) }.assertSuccess().size)
        assertEquals(Err(SocketError.Closed), withTimeout(SETTLE) { peer.readExactly(1) })
        assertEquals(emptyList(), peer.takeReceivedFds(1))
    }

    private fun openedPipe(): Pipe = pipe().also {
        opened += it.readEnd
        opened += it.writeEnd
    }

    private data class Connected(val client: UnixSocket, val peer: UnixSocket)

    private fun connectedPair(): Connected =
        UnixSocket.pair().assertSuccess().let { Connected(client = it.one, peer = it.other) }.also {
            opened += it.client
            opened += it.peer
        }

    private companion object {
        val SETTLE = 5.seconds
        const val MAX_FDS = 253
        const val QUEUED_BYTES = 1024 * 1024

        /** Long enough for a write started before it to be waiting. */
        val WAITING = 100.milliseconds
    }
}
