package com.fromwau.kern.socket

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.coroutines.runBlocking
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [Outbox] over [SplittingConnection], which takes a write in two sends and lets a test act between them. */
@OptIn(ExperimentalAtomicApi::class)
class OutboxTest {
    @Test
    fun `a close made while a write is half sent still sends the rest`() = runBlocking<Unit> {
        val released = AtomicBoolean(false)
        val users = Users(release = { released.store(true) })
        val connection = SplittingConnection(betweenSends = users::close)
        val outbox = Outbox(connection, users)
        val message = ByteArray(MESSAGE_BYTES) { it.toByte() }

        assertTrue(users.enter())
        val written = outbox.send(message, emptyList())
        users.leave()

        assertEquals(Ok(Unit), written)
        eventually { released.load() }
        assertContentEquals(message, connection.sent())
    }

    private companion object {
        const val MESSAGE_BYTES = 10
    }
}

/**
 * A connection that takes half of the first send and runs [betweenSends], then takes nothing more until a wait for
 * room, and everything after it.
 */
private class SplittingConnection(private val betweenSends: () -> Unit) : Connection {
    private val lock = reentrantLock()
    private val taken = mutableListOf<Byte>()
    private var split = false
    private var full = false

    fun sent(): ByteArray = lock.withLock { taken.toByteArray() }

    override fun send(
        bytes: ByteArray,
        from: Int,
        fds: List<OwnedFd>,
    ): Sent {
        val firstSend = lock.withLock {
            if (full) return Sent.NothingYet
            !split.also { split = true }
        }
        val count = if (firstSend) (bytes.size - from) / 2 else bytes.size - from
        lock.withLock {
            taken += bytes.slice(from until from + count)
            full = firstSend
        }
        if (firstSend) betweenSends()
        return Sent.Bytes(count)
    }

    override suspend fun awaitWritable(): EmptyResult<SocketError> {
        lock.withLock { full = false }
        return Ok(Unit)
    }

    override fun receive(
        into: ByteArray,
        fds: MutableList<OwnedFd>,
    ): Received = Received.NothingYet

    override suspend fun awaitReadable(): EmptyResult<SocketError> = Ok(Unit)

    override fun finishSending(): EmptyResult<SocketError> = Ok(Unit)

    override fun close() {}
}
