package com.fromwau.kern.socket

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.createDirectories
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.mapError
import com.fromwau.kern.result.onError
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path

/** Why [UnixSocketServer.Companion.listenPrivately] could not listen. */
public sealed interface PrivateListenError : ResultError {
    override val errorType: String get() = "PrivateListen.${this::class.simpleName}"

    /**
     * The socket's folder, or a parent of it, could not be made.
     *
     * @property cause why, as kern `fs` reports it.
     */
    public data class NoFolder(val cause: FileError) : PrivateListenError

    /**
     * The socket could not listen, as when another server holds it.
     *
     * @property cause why, as [UnixSocketServer.listen] reports it.
     */
    public data class NoListening(val cause: ListenError) : PrivateListenError
}

/**
 * Listens at [path], making its folder and the folder's parents where they are missing, each one only this user may
 * enter, so no other account can connect. A folder that already exists keeps its own mode, as `$XDG_RUNTIME_DIR`'s
 * 0700 does.
 *
 * ```kotlin
 * val server = UnixSocketServer.listenPrivately(path).getOrElse { return Err(it) }
 * server.use { it.serve { client -> client.readLine() } }
 * ```
 *
 * @param path where the socket file goes.
 * @param dispatcher where the folders are made and the system calls of the listen run; defaults to `Dispatchers.IO`.
 * @return the server; [PrivateListenError.NoFolder] where a folder could not be made, and
 *   [PrivateListenError.NoListening] with why [UnixSocketServer.listen] failed.
 */
public suspend fun UnixSocketServer.Companion.listenPrivately(
    path: Path,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
): Result<UnixSocketServer, PrivateListenError> {
    val folder = path.parent?.let { withContext(dispatcher) { it.createDirectories(ownerOnly = true) } }
    folder?.onError { return Err(PrivateListenError.NoFolder(it)) }
    return listen(path.toString(), dispatcher).mapError { PrivateListenError.NoListening(it) }
}

/**
 * Hands each connection made to [onClient], in a coroutine of its own, and closes it once [onClient] returns.
 * Several clients are served at once.
 *
 * @param onClient serves one client. A throw from it is not caught: it cancels the other clients and this call,
 *   and reaches you.
 * @return why taking the next connection failed, [SocketError.Closed] once this server is closed. It returns only
 *   then, and only after every client still being served has been.
 */
public suspend fun UnixSocketServer.serve(onClient: suspend (UnixSocket) -> Unit): SocketError =
    coroutineScope {
        acceptEach { client ->
            // Also closed when the scope is cancelled before the coroutine starts, which then never runs its block.
            launch { onClient(client) }.invokeOnCompletion { client.close() }
        }
    }

private suspend fun UnixSocketServer.acceptEach(onClient: (UnixSocket) -> Unit): SocketError {
    while (true) onClient(accept().getOrElse { return it })
}
