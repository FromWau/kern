package com.fromwau.kern.socket

import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Result
import kotlin.time.Duration.Companion.milliseconds

/** A connected stream socket's descriptor, read and written without ever blocking a thread. */
internal interface Connection {
    /**
     * Reads what has arrived into [into] without waiting, never more than the system has already received, and adds
     * the descriptors that came with those bytes to [fds].
     */
    fun receive(
        into: ByteArray,
        fds: MutableList<OwnedFd>,
    ): Received

    /** Returns once a [receive] may find something, or is cancelled. */
    suspend fun awaitReadable(): EmptyResult<SocketError>

    /** Sends what of [bytes] from [from] on the system takes without waiting, [fds] with the first of them. */
    fun send(
        bytes: ByteArray,
        from: Int,
        fds: List<OwnedFd>,
    ): Sent

    /** Returns once a [send] may take something, or is cancelled. */
    suspend fun awaitWritable(): EmptyResult<SocketError>

    /** Tells the peer nothing more will be sent. */
    fun finishSending(): EmptyResult<SocketError>

    fun close()
}

/** What one read off a socket found. */
internal sealed interface Received {
    /** [count] bytes arrived; [descriptorsDropped] where the system closed descriptors sent with them. */
    data class Bytes(val count: Int, val descriptorsDropped: Boolean = false) : Received

    /** Nothing has arrived yet; [Connection.awaitReadable] waits for it. */
    data object NothingYet : Received

    /** The other end hung up or reset the connection, after everything it sent had been read. */
    data object HungUp : Received

    /** The read failed otherwise, as [error] says. */
    data class Failed(val error: SocketError) : Received
}

/** What one send on a socket did. */
internal sealed interface Sent {
    data class Bytes(val count: Int) : Sent

    /** The socket takes nothing more yet; [Connection.awaitWritable] waits until it does. */
    data object NothingYet : Sent

    data class Failed(val error: SocketError) : Sent
}

/** What one `recvmsg` reads at most, as much as a [UnixSocket] asks for. */
internal const val RECEIVE_BYTES: Int = 8192

/** What one `sendmsg` hands the system at most; a longer write takes several. */
internal const val SEND_BYTES: Int = 64 * 1024

/** How long a connect waits before it asks a listener whose backlog is full again. */
internal val BACKLOG_FULL_RETRY = 10.milliseconds

/** Why this runtime cannot reach the system's sockets, or null where it can. */
internal expect val unableToReach: NativeUnavailable?

/** Connects to the socket at [path]. */
internal expect suspend fun connectTo(path: String): Result<Connection, SocketError>

/** Two sockets connected to each other, as `socketpair` makes them. */
internal expect fun connectedPair(): Result<Pair<Connection, Connection>, SocketError>

/** A socket listening at a path. */
internal interface Listener {
    /**
     * The next connection made, or [SocketError.Closed] once [close] was called, also when it ends a wait; one accept
     * at a time.
     */
    suspend fun accept(): Result<Connection, SocketError>

    fun close()
}

/** How many connections may wait for an accept, Linux's default `somaxconn`, which also caps it. */
internal const val LISTEN_BACKLOG: Int = 4096

/** Listens at [path], where nothing answers. */
internal expect fun listenAt(path: String): Result<Listener, ListenError>

/** This error of the shared poller, met while listening, as a [ListenError]. */
internal fun SocketError.Failed.asListenError(): ListenError.Failed = ListenError.Failed(call, cause, errno)
