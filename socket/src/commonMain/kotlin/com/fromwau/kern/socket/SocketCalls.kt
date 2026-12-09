package com.fromwau.kern.socket

/**
 * The socket calls behind [Connection] and [Listener], as the JVM's FFM and Kotlin/Native reach them.
 *
 * Each call answers as the system call does, but with minus the errno where it failed, so nothing throws for a
 * refusal. Every descriptor made is a non-blocking stream socket closed on exec.
 */
internal interface SocketCalls {
    /** A new socket's descriptor. */
    fun open(): Int

    /** Fills [ends] with two sockets connected to each other; 0 where it did. */
    fun pair(ends: IntArray): Int

    /** 0 once [fd] is connected to the socket at [pathBytes], from [socketPathBytes]. */
    fun connect(
        fd: Int,
        pathBytes: ByteArray,
    ): Int

    /** 0 once [fd] is bound to [pathBytes], from [socketPathBytes]. */
    fun bind(
        fd: Int,
        pathBytes: ByteArray,
    ): Int

    /** 0 once [fd] listens with a backlog of [LISTEN_BACKLOG]. */
    fun listen(fd: Int): Int

    /** The descriptor of the next client waiting on the listening [fd]. */
    fun accept(fd: Int): Int

    /** 0 once the peer of [fd] was told nothing more will be sent. */
    fun shutdownOutput(fd: Int): Int

    /** A new descriptor closed on exec, open on the same file as [fd]. */
    fun duplicate(fd: Int): Int

    fun close(fd: Int)

    /** The memory one connection's `recvmsg` and `sendmsg` use, kept for as long as the connection is. */
    fun messages(): MessageCalls
}

/**
 * One connection's `recvmsg` and `sendmsg`, each answering the byte count or minus the errno.
 *
 * Receives run one at a time, and so do sends, though a receive and a send may run at once.
 */
internal interface MessageCalls {
    /** How long the control data the last [receive] that did not fail brought is. */
    val controlLength: Int

    /** Whether the last [receive] that did not fail discarded control data, as when the system closed descriptors. */
    val controlCut: Boolean

    /**
     * Reads up to [length] bytes into the start of [into] without waiting, and the control data with them into
     * [control], [Rights.CAPACITY] bytes long.
     */
    fun receive(
        fd: Int,
        into: ByteArray,
        length: Int,
        control: ByteArray,
    ): Long

    /** Sends [length] bytes of [bytes] from [from] without waiting, with [control] where it is not null. */
    fun send(
        fd: Int,
        bytes: ByteArray,
        from: Int,
        length: Int,
        control: ByteArray?,
    ): Long
}

internal expect val systemSocketCalls: SocketCalls
