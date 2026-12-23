package com.fromwau.kern.socket

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.map
import com.fromwau.kern.result.onError
import com.fromwau.kern.text.decodeUtf8
import com.fromwau.kern.text.encodeUtf8
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.io.Buffer
import kotlinx.io.indexOf
import kotlinx.io.readByteArray
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.cancellation.CancellationException

/**
 * A connected Unix domain socket, read and written as bytes, lines or the whole stream, and passing file descriptors.
 *
 * ```kotlin
 * UnixSocket.connect(path).getOrElse { return Err(it) }.use { socket ->
 *     socket.write("status\n".encodeToByteArray()).getOrElse { return Err(it) }
 *     socket.readLine()
 * }
 * ```
 *
 * One read may run at a time, and a read asked for while another runs is [SocketError.ReadInProgress]. Writes may
 * come from several coroutines at once, each sent whole, and a read and a write may run at once.
 *
 * Cancelling a read closes the socket, since a read cut short leaves the stream at a place nobody knows.
 * A write always runs to its end and only then gives way to a cancellation, so nothing is ever sent half.
 */
@OptIn(ExperimentalAtomicApi::class)
public class UnixSocket internal constructor(private val connection: Connection) : AutoCloseable {
    /** Bytes read off the socket that no read has handed out yet, kept ready to be read from. */
    private val unread = Buffer()
    private val chunk = ByteArray(RECEIVE_BYTES)

    private val users = Users(release = ::release)
    private val outbox = Outbox(connection, users)
    private val reading = AtomicBoolean(false)

    /** Descriptors that arrived and nobody has taken yet, oldest first. */
    private val fds = ArrayDeque<OwnedFd>()
    private val fdsLock = SynchronizedObject()

    /**
     * Sends [bytes], and [fds] with them, which the peer receives as descriptors of its own.
     *
     * Returns once the system holds all but at most 1 MiB of what was written, which goes on being sent in the
     * background, also after a close, for as long as the peer takes it. The descriptors stay yours: sending copies
     * them, so close each once you no longer need it.
     *
     * A close while the write waits ends it. Where none of [bytes] had gone out yet, nothing of it is sent and it is
     * [SocketError.Closed], so you may close [fds] at once; where some had, the rest follows in the background and
     * the write succeeds.
     *
     * @param bytes what to send.
     * @param fds descriptors the peer receives with the first of [bytes], at most 253.
     * @return [SocketError.Closed] where this socket is closed or the peer hung up, [SocketError.FdsWithoutBytes]
     *   where [fds] come without [bytes] to carry them, [SocketError.TooManyFds] past 253 of them, and
     *   [SocketError.Failed] where the system fails the send otherwise. Nothing is sent when [fds] are refused.
     */
    public suspend fun write(
        bytes: ByteArray,
        fds: List<OwnedFd> = emptyList(),
    ): EmptyResult<SocketError> {
        if (fds.isNotEmpty() && bytes.isEmpty()) return Err(SocketError.FdsWithoutBytes)
        if (fds.size > Rights.MAX_FDS) return Err(SocketError.TooManyFds(fds.size))
        if (!users.enter()) return Err(SocketError.Closed)
        val written = try {
            withContext(NonCancellable) { outbox.send(bytes, fds) }
        } finally {
            users.leave()
        }
        currentCoroutineContext().ensureActive()
        return written
    }

    /** Says nothing more will be written, which is how some peers learn a request is whole. */
    public suspend fun finishWriting(): EmptyResult<SocketError> {
        if (!users.enter()) return Err(SocketError.Closed)
        return try {
            outbox.flush().getOrElse { return Err(it) }
            connection.finishSending()
        } finally {
            users.leave()
        }
    }

    /**
     * The oldest [count] descriptors that arrived with what was read and that nobody has taken, fewer where fewer
     * are waiting. Each is yours to close.
     *
     * A descriptor arrives with the first byte the peer sent it with, so once that byte has been read it is here.
     * Those still here when the socket closes are closed with it.
     *
     * @param count how many to take at most; none where it is 0 or less.
     */
    public fun takeReceivedFds(count: Int): List<OwnedFd> = synchronized(fdsLock) {
        List(count.coerceIn(0, fds.size)) { fds.removeFirst() }
    }

    /**
     * Exactly [count] bytes, waiting for as many as have not arrived yet.
     *
     * @return the bytes; [SocketError.Closed] where the other end hangs up first or this socket is closed,
     *   [SocketError.ReadInProgress] where another read runs, [SocketError.NegativeCount] where [count] is below 0,
     *   [SocketError.DescriptorsDropped] where the system closed descriptors sent with the bytes it reached, and
     *   [SocketError.Failed] where waiting for or reading the socket fails.
     */
    public suspend fun readExactly(count: Int): Result<ByteArray, SocketError> = reading {
        if (count < 0) return@reading Err(SocketError.NegativeCount(count))
        while (unread.size < count) {
            fill().onError { return@reading Err(it) }
        }
        Ok(unread.readByteArray(count))
    }

    /**
     * The next line as UTF-8, without its [terminator].
     *
     * Whatever arrives after the line stays here for the next read, so a protocol that turns from lines to
     * bytes can call [readExactly] next and miss nothing.
     *
     * @param terminator what ends a line; an empty one ends an empty line at once.
     * @return the line; [SocketError.Closed] where the other end hangs up before one ends or this socket is
     *   closed, [SocketError.ReadInProgress] where another read runs, [SocketError.DescriptorsDropped] where the
     *   system closed descriptors sent with the bytes it reached, and [SocketError.Failed] where waiting for or
     *   reading the socket fails.
     */
    public suspend fun readLine(terminator: String = "\n"): Result<String, SocketError> {
        val end = terminator.encodeUtf8()
        return reading { nextLine(end) }
    }

    /**
     * Everything until the other end stops writing.
     *
     * @return the bytes, also once this socket is closed during the read; [SocketError.ReadInProgress] where
     *   another read runs, [SocketError.DescriptorsDropped] where the system closed descriptors sent with the bytes
     *   it reached, and [SocketError.Failed] where waiting for or reading the socket fails.
     */
    public suspend fun readToEnd(): Result<ByteArray, SocketError> = reading {
        val ended = fillToEnd()
        if (ended == SocketError.Closed) Ok(unread.readByteArray()) else Err(ended)
    }

    /** Every line until the other end hangs up, which ends the flow with [SocketError.Closed]. */
    public fun lines(terminator: String = "\n"): Flow<Result<String, SocketError>> = flow {
        while (true) {
            val line = readLine(terminator).getOrElse {
                emit(Err(it))
                return@flow
            }
            emit(Ok(line))
        }
    }

    /**
     * Closes the socket, and the descriptors that arrived and were not taken: a read waiting on it, and every read or
     * write after, is [SocketError.Closed]. A write waiting on it ends as [write] says.
     */
    override fun close() {
        users.close()
    }

    private suspend fun nextLine(end: ByteArray): Result<String, SocketError> {
        var from = 0L
        while (true) {
            val at = unread.positionOf(end, from)
            if (at >= 0) {
                val line = unread.readByteArray(at.toInt()).decodeUtf8()
                unread.skip(end.size.toLong())
                return Ok(line)
            }
            // A terminator split across two reads starts no earlier than this.
            from = maxOf(0L, unread.size - end.size + 1)
            fill().onError { return Err(it) }
        }
    }

    /** Reads more into [unread], or says why nothing more comes, a hang-up only once every byte before it was read. */
    private suspend fun fill(): EmptyResult<SocketError> {
        val arrived = mutableListOf<OwnedFd>()
        while (true) {
            val received = connection.receive(chunk, arrived)
            if (arrived.isNotEmpty()) {
                synchronized(fdsLock) { fds.addAll(arrived) }
                arrived.clear()
            }
            when (received) {
                is Received.Bytes -> {
                    unread.write(chunk, 0, received.count)
                    return if (received.descriptorsDropped) Err(SocketError.DescriptorsDropped) else Ok(Unit)
                }

                Received.NothingYet -> users.awaitUnlessClosed { connection.awaitReadable() }.onError { return Err(it) }
                Received.HungUp -> return Err(SocketError.Closed)
                is Received.Failed -> return Err(received.error)
            }
        }
    }

    /** Fills [unread] until nothing more comes, and says why. */
    private suspend fun fillToEnd(): SocketError {
        while (true) fill().onError { return it }
    }

    private suspend fun <T> reading(work: suspend () -> Result<T, SocketError>): Result<T, SocketError> {
        if (!users.enter()) return Err(SocketError.Closed)
        if (!reading.compareAndSet(expectedValue = false, newValue = true)) {
            users.leave()
            return Err(SocketError.ReadInProgress)
        }
        return try {
            work()
        } catch (cancelled: CancellationException) {
            close()
            throw cancelled
        } finally {
            reading.store(false)
            users.leave()
        }
    }

    private fun release() {
        connection.close()
        synchronized(fdsLock) {
            fds.forEach(OwnedFd::close)
            fds.clear()
        }
    }

    public companion object {
        /**
         * Connects to the socket at [path].
         *
         * @param path the socket file to connect to.
         * @param dispatcher where the system calls of the connect run; defaults to `Dispatchers.IO`.
         * @return the socket; [SocketError.InvalidPath] where [path] is empty or holds a NUL, [SocketError.NotFound]
         *   where nothing is at [path] or a folder on the way is missing or a file, [SocketError.Refused] where
         *   something is there but nothing accepts on it, as is left behind when its server dies, [SocketError.Denied]
         *   where this user may not connect, also for a folder on the way it may not search,
         *   [SocketError.PathTooLong] where [path] does not fit in a socket address, [SocketError.Unsupported] on a
         *   JVM that cannot reach the system's sockets, and [SocketError.Failed] where connecting fails otherwise,
         *   such as [com.fromwau.kern.host.SystemCause.Loop] for a link loop on the way or when the process has as
         *   many descriptors open as it may.
         */
        public suspend fun connect(
            path: Path,
            dispatcher: CoroutineDispatcher = Dispatchers.IO,
        ): Result<UnixSocket, SocketError> = madeOn(dispatcher) {
            pathProblemOf(path)?.let { return@madeOn Err(SocketError.InvalidPath(path, it)) }
            unableToReach?.let { return@madeOn Err(SocketError.Unsupported(it)) }
            connectTo(path).map(::UnixSocket)
        }

        /**
         * Two sockets connected to each other and to nothing else, as `socketpair` makes them: what one writes the
         * other reads. Hand one end to code that talks to a peer, such as a test of a protocol, and play the peer on
         * the other, or pass one end's descriptor to a child process.
         *
         * ```kotlin
         * (val client = one, val server = other) = UnixSocket.pair().getOrElse { return Err(it) }
         * client.write("ping\n".encodeToByteArray()).getOrElse { return Err(it) }
         * server.readLine() // Ok("ping")
         * ```
         *
         * @return both ends, each yours to close; [SocketError.Unsupported] on a JVM that cannot reach the system's
         *   sockets, and [SocketError.Failed] where the system makes no pair, such as when the process has as many
         *   descriptors open as it may.
         */
        public fun pair(): Result<UnixSocketPair, SocketError> {
            unableToReach?.let { return Err(SocketError.Unsupported(it)) }
            return connectedPair().map { (val one, val other) -> UnixSocketPair(UnixSocket(one), UnixSocket(other)) }
        }
    }
}

/** Two sockets connected to each other and to nothing else, as [UnixSocket.pair] makes them. */
public class UnixSocketPair(public val one: UnixSocket, public val other: UnixSocket)

/** Where [end] first starts at or after [from], or -1 where it does not appear whole. */
private fun Buffer.positionOf(
    end: ByteArray,
    from: Long,
): Long {
    if (end.isEmpty()) return from
    var at = indexOf(end[0], from)
    while (at >= 0 && at + end.size <= size) {
        if (end.indices.all { this[at + it] == end[it] }) return at
        at = indexOf(end[0], at + 1)
    }
    return -1
}
