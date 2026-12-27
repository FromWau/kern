@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.test.runTest

/** The line on standard error that says a sink has begun to drop entries. */
class DropReportTest {
    private val reports = atomic(listOf<String>())
    private val logger = Logger().also { logger ->
        logger.reportFailuresTo { report ->
            while (true) {
                val before = reports.value
                if (reports.compareAndSet(before, before + report)) break
            }
        }
        logger.removeAll()
    }
    private val log = logger.tag("app")
    private val open = atomic(true)
    private val fullLine = "kern.logger: sink \"narrow\" drops entries: its queue of 2 is full"

    private val failedLine =
        "kern.logger: sink \"narrow\" lost 1 entry whose log call failed: ${IllegalStateException("full")}"

    @AfterTest
    fun cleanup() {
        open.value = true
        logger.removeAll()
    }

    /** A sink with room for two, which writes only while [open]. */
    private fun narrowRecorder() = Recorder(
        name = "narrow",
        onFailure = SinkFailure.Retry(backoff = 2.milliseconds),
        capacity = 2,
        failWith = { _, _ -> refused.takeUnless { open.value } },
    )

    private fun narrowSink(): InstalledSink = logger.addOrFail(narrowRecorder())

    /** Fills the queue of [installed] until it drops, then lets it write everything left. */
    private suspend fun burst(installed: InstalledSink) {
        val dropped = installed.health.value.dropped
        open.value = false
        repeat(10) { log.i { "entry $it" } }
        assertEquals(true, installed.health.value.dropped > dropped, "the burst dropped nothing")
        open.value = true
        eventually { installed.queued == 0 }
    }

    private fun dropLines(): List<String> = reports.value.filterNot { it.contains(" failed: ") }

    @Test
    fun `the first drop of a full queue is one line on standard error`() = runTest {
        burst(narrowSink())

        eventually { dropLines().isNotEmpty() }
        assertEquals(listOf(fullLine), dropLines())
    }

    @Test
    fun `a first drop whose log call failed before the report is reported by the next mend`() = runTest {
        val sink = Recorder(
            name = "narrow",
            onFailure = SinkFailure.Retry(backoff = 1.minutes),
            capacity = 2,
            failWith = { _, _ -> refused },
        )
        val installed = logger.addOrFail(sink)
        log.i { "fails" }
        eventually { installed.health.value.failures == 1L && installed.isAsleep }
        repeat(2) { log.i { "fills" } }
        logger.failAt = { if (it == Logger.Step.QUEUED) error("full") }
        log.i { "drops the first" }
        logger.failAt = null
        // The one that waits for its retry has left the queue's two places.
        assertEquals(3, installed.queued)
        assertEquals(emptyList(), dropLines())

        logger.mend()

        eventually { dropLines().isNotEmpty() }
        assertEquals(listOf(fullLine), dropLines())
        assertEquals(1, installed.health.value.dropped)
    }

    /** Has one log call fail, and then [step] of the health read that looks at what it lost. */
    private suspend fun reportsAfterFailing(step: Logger.Step): List<String> {
        val installed = narrowSink()
        logger.failAt = { if (it == Logger.Step.OFFERING) error("full") }
        log.i { "fails" }
        logger.failAt = { if (it == step) error("full") }
        val _ = installed.health.value
        logger.failAt = null
        assertEquals(emptyList(), reports.value)

        logger.mend()

        eventually { reports.value.isNotEmpty() }
        assertEquals(1, installed.health.value.dropped)
        return reports.value
    }

    @Test
    fun `the loss of a failed log call is reported though the first look at it failed at the report`() = runTest {
        assertEquals(listOf(failedLine), reportsAfterFailing(Logger.Step.REPORTING))
    }

    @Test
    fun `the loss of a failed log call is reported though the first look at it failed at the count`() = runTest {
        assertEquals(listOf(failedLine), reportsAfterFailing(Logger.Step.FOLDING))
    }

    @Test
    fun `a sink that drops in bursts and writes everything between them is reported once`() = runTest {
        val installed = narrowSink()

        repeat(5) { burst(installed) }

        eventually { dropLines().isNotEmpty() }
        realDelay(50.milliseconds)
        assertEquals(listOf(fullLine), dropLines())
    }

    @Test
    fun `a drop is reported again after the sink wrote with none dropped for the quiet time`() = runTest {
        logger.dropReportQuiet.store(100.milliseconds)
        val installed = narrowSink()
        burst(installed)
        eventually { dropLines().size == 1 }
        realDelay(150.milliseconds)
        log.i { "written after the quiet time" }
        eventually { installed.queued == 0 }

        burst(installed)

        eventually { dropLines().size == 2 }
        assertEquals(List(2) { fullLine }, dropLines())
    }

    @Test
    fun `entries a sink lost by itself are reported once`() = runTest {
        val sink = Recorder(
            name = "losing",
            onWrite = { reportDroppedBySink(3, Instant.DISTANT_PAST, Instant.DISTANT_PAST) },
        )
        val _ = logger.addOrFail(sink)

        repeat(3) { log.i { "entry $it" } }
        val _ = logger.awaitFlushed()

        assertEquals(listOf("kern.logger: sink \"losing\" lost 3 entries it had taken"), reports.value)
    }

    @Test
    fun `entries a failure costs add no line to the one of the failure`() = runTest {
        val installed = logger.addOrFail(
            Recorder("failing", onFailure = SinkFailure.Drop(backoff = 1.minutes), failWith = { _, _ -> refused }),
        )

        repeat(5) { log.i { "entry $it" } }
        eventually { installed.health.value.dropped == 5L }
        val _ = logger.awaitClosed(Duration.ZERO)

        assertEquals(listOf("kern.logger: sink \"failing\" failed: $refused"), reports.value)
    }

    @Test
    fun `a sink taken out of the config leaves no open report behind`() = runTest {
        val narrow = narrowSink()
        burst(narrow)
        val failing = logger.addOrFail(Recorder("failing", failWith = { _, _ -> refused }))
        log.i { "fails" }
        eventually { failing.health.value.failures > 0 && logger.openReports.load() == 2 }

        logger.removeAll()

        eventually { logger.draining.value.isEmpty() }
        eventually { logger.openReports.load() == 0 }
    }

    @Test
    fun `a reload that builds a dropping sink anew does not repeat the line`() = runTest {
        burst(narrowSink())
        eventually { dropLines().size == 1 }

        logger.replaceWith(narrowRecorder())
        burst(logger.sinks.value.single())

        realDelay(50.milliseconds)
        assertEquals(listOf(fullLine), dropLines())
    }
}
