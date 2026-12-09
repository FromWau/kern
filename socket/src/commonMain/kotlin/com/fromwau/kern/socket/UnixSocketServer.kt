package com.fromwau.kern.socket

import com.fromwau.kern.fs.FileType
import com.fromwau.kern.fs.delete
import com.fromwau.kern.fs.fileType
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.map
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.files.Path
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * A Unix domain socket listening at a path, handing out each connection made to it as a [UnixSocket].
 *
 * ```kotlin
 * val server = UnixSocketServer.listen(path).getOrElse { return Err(it) }
 * while (true) {
 *     val client = server.accept().getOrElse { break }
 *     scope.launch { client.use { it.readLine() } }
 * }
 * ```
 */
@OptIn(ExperimentalAtomicApi::class)
public class UnixSocketServer private constructor(
    private val listener: Listener,
    private val path: String,
) : AutoCloseable {
    private val open = AtomicBoolean(true)

    // The listener has room for one accept waiting on it, so the others wait here for their turn.
    private val accepting = Mutex()

    /**
     * The next connection made, waiting for one. Accepts asked for at once take one connection each, in turn.
     *
     * @return the client's socket; [SocketError.Closed] once this server is closed, also when that ends the wait,
     *   and [SocketError.Failed] where the system fails the accept, such as when the process has as many descriptors
     *   open as it may.
     */
    public suspend fun accept(): Result<UnixSocket, SocketError> =
        accepting.withLock { listener.accept() }.map(::UnixSocket)

    /**
     * Stops listening and removes the socket file, so a client finds [SocketError.NotFound] rather than a dead one.
     * Closing it again does nothing, and leaves the file of a server listening at the same path since.
     */
    override fun close() {
        if (!open.compareAndSet(expectedValue = true, newValue = false)) return
        listener.close()
        val _ = Path(path).delete()
    }

    public companion object {
        /**
         * Listens at [path], whose folder has to exist.
         *
         * A socket file there that nothing answers on any more, as a server that died leaves behind, is replaced.
         * Anything else at [path] stays as it is: a server that answers, a regular file, a folder or a link.
         *
         * Two servers started at the same moment over one such dead socket file can both succeed, the one that
         * listened first then out of reach. A program that may be started twice takes kern `fs`'s `singleInstance` lock
         * before it listens.
         *
         * @param path where the socket file goes.
         * @param dispatcher where the system calls of the listen run; defaults to `Dispatchers.IO`.
         * @return the server; [ListenError.InvalidPath] where [path] is empty or holds a NUL or half a surrogate
         *   pair, [ListenError.InUse] where a server answers at [path], [ListenError.AlreadyExists]
         *   where something else that is not a dead socket file is there, [ListenError.NotFound] where its folder
         *   does not exist, [ListenError.Denied] where this user may not make a file in it, [ListenError.PathTooLong]
         *   where [path] does not fit in a socket address, [ListenError.Unsupported] on a JVM that cannot reach the
         *   system's sockets, and [ListenError.Failed] where the socket cannot be made otherwise, such as when the
         *   process has as many descriptors open as it may.
         */
        public suspend fun listen(
            path: String,
            dispatcher: CoroutineDispatcher = Dispatchers.IO,
        ): Result<UnixSocketServer, ListenError> = madeOn(dispatcher) {
            pathProblemOf(path)?.let { return@madeOn Err(ListenError.InvalidPath(path, it)) }
            unableToReach?.let { return@madeOn Err(ListenError.Unsupported(it)) }
            when (val probe = UnixSocket.connect(path, dispatcher)) {
                is Result.Success -> {
                    probe.value.close()
                    return@madeOn Err(ListenError.InUse(path))
                }

                // A connect to a regular file is refused too, so only a socket file is taken for a dead server's.
                is Result.Error -> if (probe.error is SocketError.Refused && Path(path).isSocketFile()) {
                    // A failed delete leaves the file, which the listen below then reports.
                    val _ = Path(path).delete()
                }
            }
            listenAt(path).map { UnixSocketServer(it, path) }
        }

        private fun Path.isSocketFile(): Boolean = fileType(followLinks = false) == Ok(FileType.Socket)
    }
}
