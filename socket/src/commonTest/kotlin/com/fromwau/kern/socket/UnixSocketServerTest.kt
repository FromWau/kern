package com.fromwau.kern.socket

import com.fromwau.kern.fs.FileType
import com.fromwau.kern.fs.createDirectories
import com.fromwau.kern.fs.createSymlink
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.exists
import com.fromwau.kern.fs.fileType
import com.fromwau.kern.fs.readText
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.test.support.linuxNumber
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** [UnixSocketServer] and [UnixSocket] talking to each other. */
class UnixSocketServerTest {
    private val scratch = scratchDir()
    private val path = Path(scratch, "server").toString()
    private val opened = mutableListOf<AutoCloseable>()

    @AfterTest
    fun tearDown() {
        opened.forEach { it.close() }
        scratch.deleteRecursively().assertSuccess()
    }

    @Test
    fun `a client and the server it connects to trade a line each way`() = runBlocking<Unit> {
        val server = UnixSocketServer.listen(path).assertSuccess().also(opened::add)
        val accepted = async { server.accept() }
        val client = UnixSocket.connect(path).assertSuccess().also(opened::add)
        val peer = withTimeout(SETTLE) { accepted.await() }.assertSuccess().also(opened::add)

        client.write("background next\n".encodeToByteArray()).assertSuccess()
        assertEquals(Ok("background next"), withTimeout(SETTLE) { peer.readLine() })

        peer.write("ok\n".encodeToByteArray()).assertSuccess()
        assertEquals(Ok("ok"), withTimeout(SETTLE) { client.readLine() })
    }

    @Test
    fun `a socket path with half a surrogate pair is refused on listen and connect and makes no file`() =
        runBlocking<Unit> {
            val half = Path(scratch, "a\uD800").toString()

            assertEquals(Err(ListenError.InvalidPath(half, PathProblem.Unpaired)), UnixSocketServer.listen(half))
            assertEquals(Err(SocketError.InvalidPath(half, PathProblem.Unpaired)), UnixSocket.connect(half))
            assertEquals(emptyList(), SystemFileSystem.list(scratch).map { it.name })
        }

    @Test
    fun `a socket path holding a NUL is refused on listen and connect and makes no file`() = runBlocking<Unit> {
        val nul = Path(scratch, "a\u0000b").toString()

        assertEquals(Err(ListenError.InvalidPath(nul, PathProblem.Nul)), UnixSocketServer.listen(nul))
        assertEquals(Err(SocketError.InvalidPath(nul, PathProblem.Nul)), UnixSocket.connect(nul))
        assertEquals(emptyList(), SystemFileSystem.list(scratch).map { it.name })
    }

    @Test
    fun `an empty socket path is refused on listen and connect`() = runBlocking<Unit> {
        assertEquals(Err(ListenError.InvalidPath("", PathProblem.Empty)), UnixSocketServer.listen(""))
        assertEquals(Err(SocketError.InvalidPath("", PathProblem.Empty)), UnixSocket.connect(""))
    }

    @Test
    fun `a connect through a link loop is Failed Loop as connect answers`() = runBlocking<Unit> {
        val loop = Path(scratch, "loop")
        loop.createSymlink(Path("loop")).assertSuccess()
        val through = Path(loop, "server").toString()

        assertEquals(
            Err(SocketError.Failed(SocketCall.Connect, SystemCause.Loop, Errno.ELOOP.linuxNumber)),
            UnixSocket.connect(through),
        )
    }

    @Test
    fun `a second server on a path one answers at is refused`() = runBlocking<Unit> {
        UnixSocketServer.listen(path).assertSuccess().also(opened::add)

        assertEquals(Err(ListenError.InUse(path)), UnixSocketServer.listen(path))
    }

    @Test
    fun `closing the server removes its socket file so a client finds nothing there`() = runBlocking<Unit> {
        UnixSocketServer.listen(path).assertSuccess().close()

        assertFalse(Path(path).exists())
        assertEquals(Err(SocketError.NotFound(path)), UnixSocket.connect(path))
    }

    @Test
    fun `closing a server again leaves the socket file of the next server at its path`() = runBlocking<Unit> {
        val first = UnixSocketServer.listen(path).assertSuccess()
        first.close()
        UnixSocketServer.listen(path).assertSuccess().also(opened::add)

        first.close()

        assertTrue(Path(path).exists())
    }

    @Test
    fun `closing the server ends an accept waiting on it`() = runBlocking<Unit> {
        val server = UnixSocketServer.listen(path).assertSuccess()
        val accepted = async { server.accept() }

        server.close()

        assertEquals(Err(SocketError.Closed), withTimeout(SETTLE) { accepted.await() })
    }

    @Test
    fun `a closed socket hands out nothing it read before it closed and sends nothing`() = runBlocking<Unit> {
        val server = UnixSocketServer.listen(path).assertSuccess().also(opened::add)
        val accepted = async { server.accept() }
        val client = UnixSocket.connect(path).assertSuccess()
        val peer = withTimeout(SETTLE) { accepted.await() }.assertSuccess().also(opened::add)
        peer.write("first\nsecond\n".encodeToByteArray()).assertSuccess()
        assertEquals(Ok("first"), withTimeout(SETTLE) { client.readLine() })

        client.close()

        assertEquals(Err(SocketError.Closed), client.readLine())
        assertEquals(Err(SocketError.Closed), client.write("more\n".encodeToByteArray()))
    }

    @Test
    fun `writing to a peer that hung up fails the write`() = runBlocking<Unit> {
        val server = UnixSocketServer.listen(path).assertSuccess().also(opened::add)
        val accepted = async { server.accept() }
        val client = UnixSocket.connect(path).assertSuccess().also(opened::add)
        val peer = withTimeout(SETTLE) { accepted.await() }.assertSuccess()
        val writing = async(Dispatchers.IO) {
            var written = client.write("ping\n".encodeToByteArray())
            while (written.errorOrNull() == null) written = client.write("ping\n".encodeToByteArray())
            written.errorOrNull()
        }

        peer.close()
        val failure = withTimeout(SETTLE) { writing.await() }

        assertEquals(SocketError.Closed, failure)
    }

    @Test
    fun `closing a socket ends a read waiting on it`() = runBlocking<Unit> {
        val server = UnixSocketServer.listen(path).assertSuccess().also(opened::add)
        val accepted = async { server.accept() }
        val client = UnixSocket.connect(path).assertSuccess()
        withTimeout(SETTLE) { accepted.await() }.assertSuccess().also(opened::add)
        val line = async { client.readLine() }

        client.close()

        assertEquals(Err(SocketError.Closed), withTimeout(SETTLE) { line.await() })
    }

    @Test
    fun `listening in a folder that does not exist is NotFound`() = runBlocking<Unit> {
        val inMissingFolder = Path(scratch, "absent", "server").toString()

        assertEquals(Err(ListenError.NotFound(inMissingFolder)), UnixSocketServer.listen(inMissingFolder))
    }

    @Test
    fun `listening below a file is NotFound`() = runBlocking<Unit> {
        Path(scratch, "file").writeText("notes").assertSuccess()
        val belowFile = Path(scratch, "file", "server").toString()

        assertEquals(Err(ListenError.NotFound(belowFile)), UnixSocketServer.listen(belowFile))
    }

    @Test
    fun `a path longer than a socket address holds is PathTooLong for a listen and a connect`() = runBlocking<Unit> {
        val tooLong = Path(scratch, "s".repeat(SUN_PATH_BYTES)).toString()
        Path(tooLong).writeText("").assertSuccess()

        assertEquals(Err(ListenError.PathTooLong(tooLong)), UnixSocketServer.listen(tooLong))
        assertEquals(Err(SocketError.PathTooLong(tooLong)), UnixSocket.connect(tooLong))
    }

    @Test
    fun `listening privately makes the missing folder and serves two clients at once`() = runBlocking<Unit> {
        val nested = Path(scratch, "runtime", "kern", "server")
        val server = UnixSocketServer.listenPrivately(nested).assertSuccess().also(opened::add)
        val firstHeard = CompletableDeferred<Unit>()
        val serving = async {
            server.serve { client ->
                val line = client.readLine().assertSuccess()
                if (line == "first") firstHeard.await() else firstHeard.complete(Unit)
                client.write("$line back\n".encodeToByteArray()).assertSuccess()
            }
        }
        val first = UnixSocket.connect(nested.toString()).assertSuccess().also(opened::add)
        val second = UnixSocket.connect(nested.toString()).assertSuccess().also(opened::add)

        first.write("first\n".encodeToByteArray()).assertSuccess()
        second.write("second\n".encodeToByteArray()).assertSuccess()

        assertEquals(Ok("second back"), withTimeout(SETTLE) { second.readLine() })
        assertEquals(Ok("first back"), withTimeout(SETTLE) { first.readLine() })
        server.close()
        assertEquals(SocketError.Closed, withTimeout(SETTLE) { serving.await() })
    }

    @Test
    fun `listening privately where another server answers is refused`() = runBlocking<Unit> {
        UnixSocketServer.listen(path).assertSuccess().also(opened::add)

        assertEquals(
            Err(PrivateListenError.NoListening(ListenError.InUse(path))),
            UnixSocketServer.listenPrivately(Path(path)),
        )
    }

    @Test
    fun `what the peer wrote before it hung up is read whole though our own bytes were left unread`() =
        runBlocking<Unit> {
            val (client, peer) = connectedPair()
            // The peer never reads, so it closes with these in its queue, and Linux then resets our end.
            val flood = async(Dispatchers.IO) { writeUntilRefused(client) }

            // The megabyte keeps the reader busy, so the reset is already waiting while the frame is still unread.
            peer.write(ByteArray(FILLER_BYTES) + "exit 0\n".encodeToByteArray()).assertSuccess()
            peer.close()
            delay(WAITING)

            assertEquals(FILLER_BYTES, withTimeout(SETTLE) { client.readExactly(FILLER_BYTES) }.assertSuccess().size)
            assertEquals(Ok("exit 0"), withTimeout(SETTLE) { client.readLine() })
            assertEquals(Err(SocketError.Closed), withTimeout(SETTLE) { client.readLine() })
            assertIs<SocketError>(withTimeout(SETTLE) { flood.await() })
        }

    @Test
    fun `a peer that writes and hangs up is read to its last line and then is closed`() = runBlocking<Unit> {
        val (client, peer) = connectedPair()

        peer.write("bye\n".encodeToByteArray()).assertSuccess()
        peer.close()

        assertEquals(Ok("bye"), withTimeout(SETTLE) { client.readLine() })
        assertEquals(Err(SocketError.Closed), withTimeout(SETTLE) { client.readLine() })
    }

    @Test
    fun `cancelling a read waiting on a quiet peer returns at once and hangs up on the peer`() = runBlocking<Unit> {
        val (client, peer) = connectedPair()
        val reader = launch(Dispatchers.IO) { val _ = client.readLine() }
        delay(WAITING)

        withTimeout(SETTLE) { reader.cancelAndJoin() }

        assertEquals(Err(SocketError.Closed), client.readLine())
        assertEquals(Err(SocketError.Closed), withTimeout(SETTLE) { peer.readLine() })
    }

    @Test
    fun `a regular file at the path is left in place and the listen is AlreadyExists`() = runBlocking<Unit> {
        Path(path).writeText("notes").assertSuccess()

        assertEquals(Err(ListenError.AlreadyExists(path, FileType.Regular)), UnixSocketServer.listen(path))
        assertEquals(Ok("notes"), Path(path).readText())
    }

    @Test
    fun `a folder at the path is left in place and the listen is AlreadyExists`() = runBlocking<Unit> {
        Path(path).createDirectories().assertSuccess()

        assertEquals(Err(ListenError.AlreadyExists(path, FileType.Directory)), UnixSocketServer.listen(path))
        assertEquals(Ok(FileType.Directory), Path(path).fileType())
    }

    @Test
    fun `a link at the path is left in place even where it leads nowhere`() = runBlocking<Unit> {
        Path(path).createSymlink(Path(scratch, "absent")).assertSuccess()

        assertEquals(Err(ListenError.AlreadyExists(path, FileType.Symlink)), UnixSocketServer.listen(path))
        assertEquals(Ok(FileType.Symlink), Path(path).fileType(followLinks = false))
    }

    @Test
    fun `a socket file nothing answers on any more is replaced`() = runBlocking<Unit> {
        val elsewhere = Path(scratch, "elsewhere")
        val dead = UnixSocketServer.listen(elsewhere.toString()).assertSuccess()
        SystemFileSystem.atomicMove(elsewhere, Path(path))
        dead.close()

        val server = UnixSocketServer.listen(path).assertSuccess().also(opened::add)
        val accepted = async { server.accept() }
        UnixSocket.connect(path).assertSuccess().also(opened::add)

        withTimeout(SETTLE) { accepted.await() }.assertSuccess().also(opened::add)
    }

    @Test
    fun `two accepts waiting at once each get a connection`() = runBlocking<Unit> {
        val server = UnixSocketServer.listen(path).assertSuccess().also(opened::add)
        val first = async { server.accept() }
        val second = async { server.accept() }
        delay(WAITING)

        repeat(2) { UnixSocket.connect(path).assertSuccess().also(opened::add) }

        withTimeout(SETTLE) { first.await() }.assertSuccess().also(opened::add)
        withTimeout(SETTLE) { second.await() }.assertSuccess().also(opened::add)
    }

    @Test
    fun `a client accepted as serving is cancelled is still closed`() = runBlocking<Unit> {
        val server = UnixSocketServer.listen(path).assertSuccess().also(opened::add)
        // Both wait to be accepted, so serve takes the second before the first client's coroutine runs.
        val first = UnixSocket.connect(path).assertSuccess().also(opened::add)
        val second = UnixSocket.connect(path).assertSuccess().also(opened::add)

        val stopped = try {
            val _ = server.serve { throw ServingStopped() }
            null
        } catch (stop: ServingStopped) {
            stop
        }

        assertIs<ServingStopped>(stopped)
        assertEquals(Err(SocketError.Closed), withTimeout(SETTLE) { first.readLine() })
        assertEquals(Err(SocketError.Closed), withTimeout(SETTLE) { second.readLine() })
    }

    /** A client connected to a server of this test's own, and the server's end of it. */
    private suspend fun connectedPair(): Pair<UnixSocket, UnixSocket> {
        val server = UnixSocketServer.listen(path).assertSuccess().also(opened::add)
        val client = UnixSocket.connect(path).assertSuccess().also(opened::add)
        val peer = withTimeout(SETTLE) { server.accept() }.assertSuccess().also(opened::add)
        return client to peer
    }

    private suspend fun writeUntilRefused(socket: UnixSocket): SocketError {
        while (true) socket.write(ByteArray(CHUNK_BYTES)).errorOrNull()?.let { return it }
    }

    private class ServingStopped : Exception()

    private companion object {
        val SETTLE = 5.seconds

        /** Long enough for a read started before it to be waiting, or a close made before it to be done. */
        val WAITING = 100.milliseconds

        const val FILLER_BYTES = 1024 * 1024
        const val CHUNK_BYTES = 64 * 1024

        // sun_path, NUL included: a path of this many bytes does not fit.
        const val SUN_PATH_BYTES = 108
    }
}
