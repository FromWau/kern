package com.fromwau.kern.socket

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.map
import com.fromwau.kern.result.onError
import kotlinx.io.files.Path

// The README's samples, compiled here so they keep compiling without warnings. Nothing calls them.

private suspend fun status(path: String): Result<String, SocketError> {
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
    val (client, server) = UnixSocket.pair().getOrElse { return Err(it) }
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
