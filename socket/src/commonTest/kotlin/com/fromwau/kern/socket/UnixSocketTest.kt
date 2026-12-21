package com.fromwau.kern.socket

import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.list
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Reading and writing a [UnixSocket], against the other end of a pair that writes exactly what each test says. */
class UnixSocketTest {
    private val opened = mutableListOf<UnixSocket>()

    /** Where a read that may never return runs, so a test that fails cannot wait on it forever. */
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @AfterTest
    fun tearDown() {
        background.cancel()
        opened.forEach { it.close() }
    }

    @Test
    fun `a line split across two reads comes out whole`() = runBlocking<Unit> {
        (val socket, val peer) = connected()

        peer.send("workspa")
        val line = async { socket.readLine() }
        delay(SEPARATE_READS)
        peer.send("ce>>2\nnext")

        assertEquals(Ok("workspace>>2"), withTimeout(SETTLE) { line.await() })
    }

    @Test
    fun `a character split across two reads is not mangled`() = runBlocking<Unit> {
        (val socket, val peer) = connected()
        val bytes = "title>>a,◐ x\n".encodeToByteArray()
        val cut = bytes.indexOfFirst { it == 0xE2.toByte() } + 1

        peer.send(bytes.copyOfRange(0, cut))
        val line = async { socket.readLine() }
        delay(SEPARATE_READS)
        peer.send(bytes.copyOfRange(cut, bytes.size))

        assertEquals(Ok("title>>a,◐ x"), withTimeout(SETTLE) { line.await() })
    }

    @Test
    fun `a line decodes each bad byte sequence as the kern UTF-8 rule does`() = runBlocking<Unit> {
        (val socket, val peer) = connected()

        // E0 needs A0 to BF next, so E0, 80 and 80 are three bad parts.
        peer.send(byteArrayOf(0xE0.toByte(), 0x80.toByte(), 0x80.toByte(), '\n'.code.toByte()))

        assertEquals(Ok("\uFFFD\uFFFD\uFFFD"), withTimeout(SETTLE) { socket.readLine() })
    }

    @Test
    fun `what arrives after a line is kept for the next read`() = runBlocking<Unit> {
        (val socket, val peer) = connected()

        peer.send("OK 1234\r\n".encodeToByteArray() + byteArrayOf(1, 2, 3))

        assertEquals(Ok("OK 1234"), withTimeout(SETTLE) { socket.readLine(terminator = "\r\n") })
        assertContentEquals(byteArrayOf(1, 2, 3), withTimeout(SETTLE) { socket.readExactly(3) }.assertSuccess())
    }

    @Test
    fun `a peer that hangs up before the bytes asked for is a closed socket`() = runBlocking<Unit> {
        (val socket, val peer) = connected()

        peer.send(byteArrayOf(1, 2))
        peer.close()

        assertEquals(Err(SocketError.Closed), withTimeout(SETTLE) { socket.readExactly(3) })
    }

    @Test
    fun `a request is written whole and the answer read to its end`() = runBlocking<Unit> {
        (val socket, val peer) = connected()
        val heard = async { peer.readToEnd() }

        socket.write("j/monitors".encodeToByteArray()).assertSuccess()
        socket.finishWriting().assertSuccess()
        assertEquals("j/monitors", withTimeout(SETTLE) { heard.await() }.assertSuccess().decodeToString())
        peer.send("[]")
        peer.close()

        assertEquals("[]", withTimeout(SETTLE) { socket.readToEnd() }.assertSuccess().decodeToString())
    }

    @Test
    fun `lines go on until the peer hangs up and then say so`() = runBlocking<Unit> {
        (val socket, val peer) = connected()

        peer.send("a\nb\n")
        peer.close()

        assertEquals(listOf(Ok("a"), Ok("b"), Err(SocketError.Closed)), withTimeout(SETTLE) { socket.lines().toList() })
    }

    @Test
    fun `closing the socket ends a read that is waiting on it`() = runBlocking<Unit> {
        val socket = connected().socket
        val waiting = CompletableDeferred<Unit>()

        val line = async {
            waiting.complete(Unit)
            socket.readLine()
        }
        waiting.await()
        delay(SEPARATE_READS)
        socket.close()

        assertEquals(Err(SocketError.Closed), withTimeout(SETTLE) { line.await() })
    }

    @Test
    fun `cancelling a read closes the socket so no later read starts mid-stream`() = runBlocking<Unit> {
        val socket = connected().socket

        val reader = background.launch { val _ = socket.readLine() }
        delay(SEPARATE_READS)
        withTimeout(SETTLE) { reader.cancelAndJoin() }

        assertEquals(Err(SocketError.Closed), withTimeout(SETTLE) { socket.readLine() })
    }

    @Test
    fun `a second read while one waits is refused and the first goes on`() = runBlocking<Unit> {
        (val socket, val peer) = connected()
        val first = async { socket.readLine() }
        delay(SEPARATE_READS)

        assertEquals(Err(SocketError.ReadInProgress), socket.readExactly(1))
        peer.send("still\n")
        assertEquals(Ok("still"), withTimeout(SETTLE) { first.await() })
    }

    @Test
    fun `a negative count to read is refused and the bytes stay for the next read`() = runBlocking<Unit> {
        (val socket, val peer) = connected()
        peer.send("x")

        assertEquals(Err(SocketError.NegativeCount(-1)), socket.readExactly(-1))
        assertContentEquals("x".encodeToByteArray(), withTimeout(SETTLE) { socket.readExactly(1) }.assertSuccess())
    }

    @Test
    fun `an empty terminator ends an empty line at once`() = runBlocking<Unit> {
        val socket = connected().socket

        assertEquals(Ok(""), withTimeout(SETTLE) { socket.readLine(terminator = "") })
    }

    @Test
    fun `a write longer than the system holds at once arrives whole`() = runBlocking<Unit> {
        (val socket, val peer) = connected()
        val big = ByteArray(BIG_BYTES) { it.toByte() }

        val written = async { socket.write(big) }
        val heard = withTimeout(SETTLE) { peer.readExactly(BIG_BYTES) }.assertSuccess()

        written.await().assertSuccess()
        assertContentEquals(big, heard)
    }

    @Test
    fun `an empty write sends nothing and the socket goes on`() = runBlocking<Unit> {
        (val socket, val peer) = connected()

        assertEquals(Ok(Unit), withTimeout(SETTLE) { socket.write(ByteArray(0)) })
        socket.send("x")

        assertContentEquals("x".encodeToByteArray(), withTimeout(SETTLE) { peer.readExactly(1) }.assertSuccess())
    }

    @Test
    fun `a socket at a name not in UTF-8 listens and connects`() = runBlocking<Unit> {
        val name = (notUtf8Name(prefix = 1) ?: return@runBlocking) + ".sock"
        val dir = scratchDir()
        try {
            val path = dir / name
            UnixSocketServer.listen(path).assertSuccess().use { server ->
                val accepted = async { server.accept() }
                val client = UnixSocket.connect(path).assertSuccess().also(opened::add)
                val peer = withTimeout(SETTLE) { accepted.await() }.assertSuccess().also(opened::add)

                client.send("hello\n")

                assertEquals(Ok("hello"), withTimeout(SETTLE) { peer.readLine() })
                assertEquals(Ok(listOf(path)), dir.list())
            }
        } finally {
            dir.deleteRecursively().assertSuccess()
        }
    }

    @Test
    fun `a socket path of 107 bytes not in UTF-8 fits and 108 is PathTooLong`() = runBlocking<Unit> {
        val dir = scratchDir()
        try {
            val room = SUN_PATH_BYTES - 1 - dir.encodedBytes().size - 1
            assertTrue(room > 0, "the scratch folder $dir leaves no room for a socket name in it")
            val fits = dir / (notUtf8Name(prefix = room - 1) ?: return@runBlocking)
            val tooLong = dir / (notUtf8Name(prefix = room) ?: return@runBlocking)
            assertEquals(SUN_PATH_BYTES - 1, fits.encodedBytes().size)

            UnixSocketServer.listen(fits).assertSuccess().use {
                UnixSocket.connect(fits).assertSuccess().also(opened::add)
            }
            assertEquals(Err(ListenError.PathTooLong(tooLong)), UnixSocketServer.listen(tooLong))
            assertEquals(Err(SocketError.PathTooLong(tooLong)), UnixSocket.connect(tooLong))
        } finally {
            dir.deleteRecursively().assertSuccess()
        }
    }

    /** [prefix] `s`s then the byte E9, which is no UTF-8; null on a host whose names cannot hold it. */
    private fun notUtf8Name(prefix: Int): OsString? =
        OsString.fromEncodedBytesOrNull(ByteArray(prefix) { 's'.code.toByte() } + 0xE9.toByte())

    /** One end of a pair of this test's own, and the other end it talks to. */
    private data class Connected(val socket: UnixSocket, val peer: UnixSocket)

    private fun connected(): Connected =
        UnixSocket.pair().assertSuccess().let { Connected(socket = it.one, peer = it.other) }.also {
            opened += it.socket
            opened += it.peer
        }

    private suspend fun UnixSocket.send(text: String) = send(text.encodeToByteArray())

    private suspend fun UnixSocket.send(bytes: ByteArray) = write(bytes).assertSuccess()

    private companion object {
        /** Long enough that what the peer sends next lands in a read of its own. */
        val SEPARATE_READS = 100.milliseconds
        val SETTLE = 5.seconds
        const val BIG_BYTES = 4 * 1024 * 1024
    }
}
