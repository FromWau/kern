package com.fromwau.kern.socket

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/** [UnixSocket.pair]: two sockets of this process, connected to each other. */
class PairTest {
    @Test
    fun `the two ends of a pair trade a line each way`() = runBlocking<Unit> {
        (val left = one, val right = other) = UnixSocket.pair().assertSuccess()
        left.use {
            right.use {
                left.write("ping\n".encodeToByteArray()).assertSuccess()
                assertEquals(Ok("ping"), withTimeout(SETTLE) { right.readLine() })

                right.write("pong\n".encodeToByteArray()).assertSuccess()
                assertEquals(Ok("pong"), withTimeout(SETTLE) { left.readLine() })
            }
        }
    }

    @Test
    fun `closing one end of a pair ends the read of the other end`() = runBlocking<Unit> {
        (val left = one, val right = other) = UnixSocket.pair().assertSuccess()

        left.close()

        right.use { assertEquals(Err(SocketError.Closed), withTimeout(SETTLE) { it.readLine() }) }
    }

    @Test
    fun `closing both ends of a pair leaves no socket descriptor open`() = runBlocking<Unit> {
        val before = socketDescriptors()
        (val left = one, val right = other) = UnixSocket.pair().assertSuccess()

        left.close()
        right.close()

        assertEquals(before, socketDescriptors())
    }

    private companion object {
        val SETTLE = 5.seconds
    }
}
