package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

class SuspendingSinkThreadedTest {
    private val logger = testLogger()
    private val log = logger.tag("app")
    private val release = Gate()

    @AfterTest
    fun cleanup() {
        release.open()
        logger.removeAll()
    }

    @Test
    fun `the blocking flush and close send at once and wait for the calls`() {
        val remote = SendRecorder(onSend = { _, _ -> null.also { delay(50.milliseconds) } })
        val _ = logger.addOrFail(remote.sink)

        log.i { "1" }
        assertEquals(Ok(Flushed.FullyWritten), logger.flush())
        log.i { "2" }
        assertEquals(Ok(Unit), logger.close())

        assertEquals(listOf("1", "2"), remote.landed)
    }

    @Test
    fun `close returns by its timeout while a call hangs`() = assertClosesInTime { awaitCancellation() }

    @Test
    fun `close returns by its timeout while a call blocks its thread`() =
        assertClosesInTime { release.await(20.seconds) }

    private fun assertClosesInTime(hang: suspend () -> Unit) {
        val remote = SendRecorder(onSend = { _, _ -> null.also { hang() } })
        val _ = logger.addOrFail(remote.sink)
        log.i { "sent" }
        val started = TimeSource.Monotonic.markNow()

        val closed = logger.close(300.milliseconds)

        assertEquals(Err(CloseError(mapOf("remote" to listOf(SinkError.TimedOut(1))))), closed)
        assertTrue(started.elapsedNow() < 3.seconds, "close took ${started.elapsedNow()}")
    }

    @Test
    fun `a removed sink whose call hangs is let go of`() = runTest {
        val isSending = atomic(false)
        val remote = SendRecorder(onSend = { _, _ ->
            isSending.value = true
            awaitCancellation()
        })
        val installed = logger.addOrFail(remote.sink)
        log.i { "sent" }
        logger.removeOrFail(remote.sink)
        eventually { isSending.value }

        val done = installed.state.first { it is SinkState.Done }

        assertEquals<SinkState>(SinkState.Done.Abandoned, done)
        assertEquals(1, installed.health.value.dropped)
    }

    @Test
    fun `every flush among threads that log cuts the gathering short and nothing is lost`() = runTest {
        val remote = SendRecorder(batch = 7)
        val _ = logger.addOrFail(remote.sink)

        withContext(Dispatchers.Default) {
            coroutineScope {
                repeat(4) { thread ->
                    launch {
                        repeat(300) { round ->
                            log.i { "$thread $round" }
                            if (round % 5 == 0) assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
                        }
                    }
                }
            }
        }

        assertEquals(Ok(Unit), logger.awaitClosed())
        assertTrue(remote.sent.all { it.size <= 7 })
        assertEquals(1_200, remote.landed.toSet().size)
        assertEquals(1_200, remote.landed.size)
        val rounds = remote.landed.map { it.split(" ") }.groupBy({ it.first() }, { it.last().toInt() })
        rounds.values.forEach { assertEquals(it.sorted(), it) }
    }
}
