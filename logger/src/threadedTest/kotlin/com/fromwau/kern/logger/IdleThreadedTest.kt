package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimedValue
import kotlin.time.measureTimedValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/** A flush or close gives a slow sink its whole timeout, and one that takes nothing only its idle time. */
class IdleThreadedTest {
    private val logger = testLogger()
    private val log = logger.tag("app")
    private val release = Gate()

    @AfterTest
    fun cleanup() {
        release.open()
        logger.removeAll()
    }

    /** Takes [ENTRIES] entries in almost two seconds, which is longer than [idle]. */
    private fun slowSink() = Recorder("slow", onWrite = { Gate().await(60.milliseconds) })

    private fun stuckSink(capacity: Int = 10_000) =
        Recorder("stuck", capacity = capacity, onWrite = { release.await(20.seconds) })

    private suspend fun <T> timed(call: suspend () -> T): TimedValue<T> =
        withContext(Dispatchers.Default) { measureTimedValue { call() } }

    private fun assertGaveUpEarly(timed: TimedValue<*>) =
        assertTrue(timed.duration < timeout / 2, "waited ${timed.duration}")

    @Test
    fun `a close waits for a sink that is slow but takes entries`() = runTest {
        val sink = slowSink()
        val _ = logger.addOrFail(sink)
        repeat(ENTRIES) { log.i { "line $it" } }

        val closed = timed { logger.close(timeout, idle) }

        assertEquals(Ok(Unit), closed.value)
        assertEquals(ENTRIES, sink.entries.size)
        assertTrue(closed.duration > idle, "took only ${closed.duration}, which shows nothing")
    }

    @Test
    fun `a flush waits for a sink that is slow but takes entries`() = runTest {
        val _ = logger.addOrFail(slowSink())
        repeat(ENTRIES) { log.i { "line $it" } }

        val flushed = timed { logger.flush(timeout, idle) }

        assertEquals(Ok(Flushed.FullyWritten), flushed.value)
        assertTrue(flushed.duration > idle, "took only ${flushed.duration}, which shows nothing")
    }

    @Test
    fun `the timeout still ends the wait for a slow sink`() = runTest {
        val _ = logger.addOrFail(slowSink())
        repeat(ENTRIES) { log.i { "line $it" } }

        assertIs<Flushed.StillQueued>((logger.flush(200.milliseconds, idle) as Ok).value)
    }

    @Test
    fun `a close and a flush give up on a sink stuck in a write once it was idle`() = runTest {
        val installed = logger.addOrFail(stuckSink())
        repeat(3) { log.i { "line $it" } }

        val flushed = timed { logger.flush(timeout, idle) }
        val closed = timed { logger.close(timeout, idle) }

        assertGaveUpEarly(flushed)
        assertEquals(Ok(Flushed.StillQueued(mapOf("stuck" to Pending.TimedOut(3)))), flushed.value)
        assertGaveUpEarly(closed)
        assertEquals(installed.closeFailed(SinkError.TimedOut(3)), closed.value)
    }

    @Test
    fun `the idle time of a sink stuck in a write starts at the last step it took`() = runTest {
        // Longer than elsewhere here, so that a stall of the machine does not look like a second idle time.
        val idle = 2.seconds
        val installed = logger.addOrFail(stuckSink()) { entry ->
            Gate().await(300.milliseconds)
            entry
        }
        log.i { "line" }

        val closed = timed { logger.close(timeout, idle) }

        assertEquals(installed.closeFailed(SinkError.TimedOut(1)), closed.value)
        assertTrue(closed.duration < idle * 1.8, "waited ${closed.duration}")
    }

    @Test
    fun `the close of one sink gives up once it was idle`() = runTest {
        val installed = logger.addOrFail(stuckSink())
        log.i { "line" }

        val closed = timed { installed.close(timeout, idle) }

        assertGaveUpEarly(closed)
        assertEquals(installed.closeFailed(SinkError.TimedOut(1)), closed.value)
    }

    @Test
    fun `entries that a full queue drops are no sign that a stuck sink takes any`() = runTest {
        val sink = stuckSink(capacity = 2)
        val _ = logger.addOrFail(sink)
        val logging = launch(Dispatchers.Default) {
            while (isActive) {
                log.i { "more" }
                delay(5.milliseconds)
            }
        }
        eventually { sink.attempts == 1 }

        val flushed = timed { logger.flush(timeout, idle) }

        assertGaveUpEarly(flushed)
        logging.cancelAndJoin()
    }

    @Test
    fun `a sink stuck in its own close gets no more than the idle time`() = runTest {
        val sink = BatchRecorder("stuck", onClose = { release.await(20.seconds) })
        val installed = logger.addOrFail(sink)
        log.i { "line" }

        val closed = timed { logger.close(timeout, idle) }

        assertGaveUpEarly(closed)
        assertEquals(installed.closeFailed(SinkError.TimedOut(0)), closed.value)
    }

    private companion object {
        const val ENTRIES = 30
        val timeout = 20.seconds
        val idle = 1.seconds
    }
}
