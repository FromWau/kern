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
    fun `a pipe's end sent beside a byte arrives as a descriptor that writes into the same pipe`() =
        runBlocking<Unit> {
            val (client, peer) = connectedPair()
            val (readEnd, writeEnd) = pipe().also { opened += it.first; opened += it.second }

            client.write(byteArrayOf(1), listOf(writeEnd)).assertSuccess()
            withTimeout(SETTLE) { peer.readExactly(1) }.assertSuccess()
            val received = peer.takeReceivedFds(1).single().also(opened::add)
            received.writeAll("through".encodeToByteArray())

            assertContentEquals("through".encodeToByteArray(), readEnd.readExactly(7))
        }

    @Test
    fun `descriptors come out oldest first and no more than were asked for or arrived`() = runBlocking<Unit> {
        val (client, peer) = connectedPair()
        val first = pipe().also { opened += it.first; opened += it.second }
        val second = pipe().also { opened += it.first; opened += it.second }

        client.write(byteArrayOf(1), listOf(first.second)).assertSuccess()
        client.write(byteArrayOf(2), listOf(second.second)).assertSuccess()
        withTimeout(SETTLE) { peer.readExactly(2) }.assertSuccess()
        val one = peer.takeReceivedFds(1).also(opened::addAll)
        val rest = peer.takeReceivedFds(5).also(opened::addAll)

        assertEquals(listOf(openFileOf(first.second.number)), one.map { openFileOf(it.number) })
        assertEquals(listOf(openFileOf(second.second.number)), rest.map { openFileOf(it.number) })
    }

    @Test
    fun `descriptors nobody took are closed with the socket they arrived on`() = runBlocking<Unit> {
        val (client, peer) = connectedPair()
        val (_, writeEnd) = pipe().also { opened += it.first; opened += it.second }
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
        val (client, peer) = connectedPair()
        val (_, writeEnd) = pipe().also { opened += it.first; opened += it.second }

        client.write(byteArrayOf(1), listOf(writeEnd)).assertSuccess()
        withTimeout(SETTLE) { peer.readExactly(1) }.assertSuccess()
        val received = peer.takeReceivedFds(1).single().also(opened::add)

        assertTrue(isCloseOnExec(received.number))
    }

    @Test
    fun `the most descriptors one message carries all arrive`() = runBlocking<Unit> {
        val (client, peer) = connectedPair()
        val (_, writeEnd) = pipe().also { opened += it.first; opened += it.second }

        client.write(byteArrayOf(1), List(MAX_FDS) { writeEnd }).assertSuccess()
        withTimeout(SETTLE) { peer.readExactly(1) }.assertSuccess()

        assertEquals(MAX_FDS, peer.takeReceivedFds(MAX_FDS + 1).also(opened::addAll).size)
    }

    @Test
    fun `more descriptors than one message carries are refused and the socket goes on`() = runBlocking<Unit> {
        val (client, peer) = connectedPair()
        val (_, writeEnd) = pipe().also { opened += it.first; opened += it.second }

        assertEquals(
            Err(SocketError.TooManyFds(MAX_FDS + 1)),
            client.write(byteArrayOf(1), List(MAX_FDS + 1) { writeEnd }),
        )
        client.write(byteArrayOf(2)).assertSuccess()
        assertContentEquals(byteArrayOf(2), withTimeout(SETTLE) { peer.readExactly(1) }.assertSuccess())
    }

    @Test
    fun `descriptors without a byte to carry them are refused`() = runBlocking<Unit> {
        val (client, _) = connectedPair()
        val (_, writeEnd) = pipe().also { opened += it.first; opened += it.second }

        val written = withTimeout(SETTLE) { client.write(ByteArray(0), listOf(writeEnd)) }

        assertEquals(Err(SocketError.FdsWithoutBytes), written)
    }

    @Test
    fun `taking a negative count of descriptors takes none`() = runBlocking<Unit> {
        val (client, peer) = connectedPair()
        val (_, writeEnd) = pipe().also { opened += it.first; opened += it.second }
        client.write(byteArrayOf(1), listOf(writeEnd)).assertSuccess()
        withTimeout(SETTLE) { peer.readExactly(1) }.assertSuccess()

        assertEquals(emptyList(), peer.takeReceivedFds(-1))
        assertEquals(1, peer.takeReceivedFds(1).also(opened::addAll).size)
    }

    @Test
    fun `a write closed while its descriptors wait their turn sends nothing`() = runBlocking<Unit> {
        val (client, peer) = connectedPair()
        val (_, writeEnd) = pipe().also { opened += it.first; opened += it.second }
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

    private fun connectedPair(): Pair<UnixSocket, UnixSocket> =
        UnixSocket.pair().assertSuccess().also { opened += it.first; opened += it.second }

    private companion object {
        val SETTLE = 5.seconds
        const val MAX_FDS = 253
        const val QUEUED_BYTES = 1024 * 1024

        /** Long enough for a write started before it to be waiting. */
        val WAITING = 100.milliseconds
    }
}
