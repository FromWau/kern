package com.fromwau.kern.socket

import com.fromwau.kern.result.ResultError

/** Why a socket could not be reached or used, or stopped being usable. */
public sealed interface SocketError : ResultError {
    override val errorType: String get() = "Socket.${this::class.simpleName}"

    /**
     * There is no socket file at [path], so nothing is listening there.
     *
     * @property path the path as given.
     */
    public data class NotFound(val path: String) : SocketError

    /** The other end hung up, or this end was closed, before the read or write was done. */
    public data object Closed : SocketError

    /**
     * A socket file is at [path], but nothing accepts on it, as is left behind when its server dies.
     *
     * @property path the path as given.
     */
    public data class Refused(val path: String) : SocketError

    /** A read was asked for while another read of the same socket was still running; the running one goes on. */
    public data object ReadInProgress : SocketError

    /**
     * A read was asked for a number of bytes below 0.
     *
     * @property count the number asked for.
     */
    public data class NegativeCount(val count: Int) : SocketError

    /** Descriptors were given to write with no bytes to carry them; nothing was sent. */
    public data object FdsWithoutBytes : SocketError

    /**
     * More descriptors were given to one write than Linux sends with one message, 253; nothing was sent.
     *
     * @property count how many were given.
     */
    public data class TooManyFds(val count: Int) : SocketError

    /**
     * This JVM cannot reach the system's sockets: it runs on a system other than x86_64 or aarch64 Linux, or it
     * denies native access.
     *
     * @property reason what is missing, and how to grant native access where that is it.
     */
    public data class Unsupported(val reason: String) : SocketError

    /**
     * The socket failed for any other reason, such as a socket this user may not connect to.
     *
     * @property detail the system's word for it, such as `Permission denied`.
     */
    public data class Failed(val detail: String) : SocketError
}

/** Why [UnixSocketServer.listen] could not listen. */
public sealed interface ListenError : ResultError {
    override val errorType: String get() = "Listen.${this::class.simpleName}"

    /**
     * Something is at [path] that a server may not replace: a server that answers there, or a file, folder or link
     * that is not a dead socket file.
     *
     * @property path the path as given.
     */
    public data class InUse(val path: String) : ListenError

    /**
     * This JVM cannot reach the system's sockets, as [SocketError.Unsupported] says.
     *
     * @property reason what is missing.
     */
    public data class Unsupported(val reason: String) : ListenError

    /**
     * The socket could not be made at all, such as in a folder that does not exist.
     *
     * @property detail the system's word for it.
     */
    public data class Failed(val detail: String) : ListenError
}
