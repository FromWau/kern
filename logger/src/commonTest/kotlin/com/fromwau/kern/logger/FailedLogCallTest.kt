package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.test.runTest

/** A stack or heap that runs out inside a call costs that call, never the sink. */
class FailedLogCallTest {
    private class RanOut : Error("ran out")

    private val reports = mutableListOf<String>()
    private val logger = testLogger(reports)
    private val log = logger.tag("app")

    @AfterTest
    fun cleanup() {
        logger.failAt = null
        logger.removeAll()
    }

    private fun failOnceAt(step: Logger.Step) {
        val isDue = atomic(true)
        logger.failAt = { if (it == step && isDue.compareAndSet(expect = true, update = false)) throw RanOut() }
    }

    /** Fails one log call at [step] while the sink idles, and checks that it goes on. */
    private suspend fun assertGoesOnAfter(step: Logger.Step) {
        val sink = Recorder()
        val installed = logger.addOrFail(sink)
        log.i { "before" }
        eventually { sink.messages == listOf("before") && installed.queued == 0 }
        // Lets the worker, which is done writing, fall idle.
        realDelay(20.milliseconds)
        failOnceAt(step)

        val _ = assertFailsWith<RanOut> { log.i { "fails" } }
        log.i { "after" }

        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        assertEquals(listOf("before", "fails", "after"), sink.messages)
        logger.removeOrFail(sink)
        eventually { installed.state.value == SinkState.Done.Closed }
        assertEquals(1, sink.closes)
    }

    @Test
    fun `a sink goes on after a log call failed once its entry was queued`() = runTest {
        assertGoesOnAfter(Logger.Step.QUEUED)
    }

    @Test
    fun `a sink goes on after a log call failed as it began to wake the worker`() = runTest {
        assertGoesOnAfter(Logger.Step.WAKING)
    }

    @Test
    fun `a sink goes on after a log call failed having woken the worker`() = runTest {
        assertGoesOnAfter(Logger.Step.WOKEN)
    }

    @Test
    fun `a sink goes on and is closed once removed after a log call failed as it left`() = runTest {
        assertGoesOnAfter(Logger.Step.LEAVING)
    }

    @Test
    fun `the next log call alone wakes a worker that a failed one did not`() = runTest {
        listOf(Logger.Step.QUEUED, Logger.Step.WAKING).forEach { step ->
            val sink = Recorder("$step")
            val installed = logger.addOrFail(sink)
            log.i { "before" }
            eventually { installed.queued == 0 }
            realDelay(20.milliseconds)
            failOnceAt(step)
            val _ = assertFailsWith<RanOut> { log.i { "fails" } }

            log.i { "after" }

            eventually { sink.messages == listOf("before", "fails", "after") }
            logger.removeOrFail(sink)
        }
    }

    @Test
    fun `a flush cuts a retry short after another flush failed to`() = runTest {
        val isRefusing = atomic(true)
        val sink = Recorder(
            onFailure = SinkFailure.Retry(backoff = 10.minutes),
            failWith = { _, _ -> if (isRefusing.value) refused else null },
        )
        val installed = logger.addOrFail(sink)
        log.i { "retried" }
        eventually { installed.health.value.failures == 1L }
        realDelay(20.milliseconds)
        isRefusing.value = false
        failOnceAt(Logger.Step.WAKING)
        val _ = assertFailsWith<RanOut> { logger.awaitFlushed() }

        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())

        assertEquals(listOf("retried"), sink.messages)
    }

    @Test
    fun `a worker that fails between calls into its sink loses what it held and goes on`() = runTest {
        val sink = Recorder()
        val installed = logger.addOrFail(sink)
        failOnceAt(Logger.Step.WRITING)

        log.i { "lost" }
        eventually { installed.health.value.dropped == 1L }
        log.i { "after" }
        val _ = logger.awaitFlushed()

        assertEquals("after", sink.messages.last())
        assertTrue(reports.any { "its worker failed" in it }, "$reports")
        logger.removeOrFail(sink)
        eventually { installed.state.value == SinkState.Done.Closed }
    }

    @Test
    fun `a worker that fails again as it recovers goes on`() = runTest {
        val sink = Recorder()
        val installed = logger.addOrFail(sink)
        val due = atomic(setOf(Logger.Step.WRITING, Logger.Step.RECOVERING))
        logger.failAt = { step ->
            if (step in due.value) {
                due.value -= step
                throw RanOut()
            }
        }

        log.i { "lost" }
        eventually { due.value.isEmpty() }
        log.i { "after" }

        eventually { sink.messages.lastOrNull() == "after" }
        assertEquals(1, installed.health.value.dropped)
    }
}
