package com.fromwau.kern.socket

import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.flatMap
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.map
import com.fromwau.kern.result.onError
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

// The README's samples, compiled here so they keep compiling without warnings. The test at the end runs the quick
// start's ask; nothing calls the rest.

private suspend fun ask(path: Path, request: String): Result<String, SocketError> =
    UnixSocket.connect(path).flatMap { socket ->
        socket.use { it.write("$request\n".encodeToByteArray()).flatMap { _ -> it.readLine() } }
    }

// The quick start's main, renamed so that this file declares no entry point.
private fun quickStartMain() = runBlocking {
    when (val answer = ask(Path("/run/user/1000/myapp.sock"), "status")) {
        is Result.Success -> println("the server says ${answer.value}")
        is Result.Error -> println("no answer: ${answer.error}")
    }
}

private suspend fun status(path: Path): Result<String, SocketError> {
    val socket = UnixSocket.connect(path).getOrElse { return Err(it) }
    return socket.use {
        it.write("status\n".encodeToByteArray()).getOrElse { error -> return Err(error) }
        it.readLine()
    }
}

private suspend fun serveEcho(path: Path): EmptyResult<PrivateListenError> {
    val server = UnixSocketServer.listenPrivately(path).getOrElse { return Err(it) }
    val stopped = server.serve { client ->
        val line = client.readLine().getOrElse { return@serve }
        client.write("$line\n".encodeToByteArray()).onError { println("client went away: $it") }
    }
    println("stopped serving: $stopped")
    return Ok(Unit)
}

private suspend fun pingPong(): Result<String, SocketError> {
    (val client = one, val server = other) = UnixSocket.pair().getOrElse { return Err(it) }
    client.use {
        server.use {
            client.write("ping\n".encodeToByteArray()).getOrElse { return Err(it) }
            return server.readLine()
        }
    }
}

private suspend fun handOver(
    socket: UnixSocket,
    file: OwnedFd,
): EmptyResult<SocketError> = socket.write(byteArrayOf(1), fds = listOf(file))

private suspend fun takeOver(socket: UnixSocket): Result<OwnedFd?, SocketError> =
    socket.readExactly(1).map { socket.takeReceivedFds(1).singleOrNull() }

class ReadmeSnippetsTest {
    private val scratch = scratchDir()

    @AfterTest
    fun tearDown() {
        scratch.deleteRecursively().assertSuccess()
    }

    @Test
    fun `the quick start sends a line and gets the answer of the server`() = runBlocking<Unit> {
        val path = Path(scratch, "myapp.sock")
        UnixSocketServer.listen(path).assertSuccess().use { server ->
            val serving = async {
                server.accept().assertSuccess().use { client ->
                    val request = client.readLine().assertSuccess()
                    client.write("ok to $request\n".encodeToByteArray()).assertSuccess()
                }
            }

            assertEquals(Ok("ok to status"), withTimeout(5.seconds) { ask(path, "status") })
            withTimeout(5.seconds) { serving.await() }
        }
    }
}
