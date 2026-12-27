package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlinx.coroutines.test.runTest

/** The report of a first drop by a log call that waited for room, where the call fails before it. */
class DropReportThreadedTest {
    private val reports = atomic(listOf<String>())
    private val logger = Logger().also { logger ->
        logger.reportFailuresTo { report -> reports.update { it + report } }
        logger.removeAll()
    }
    private val log = logger.tag("app")

    @AfterTest
    fun cleanup() {
        logger.failAt = null
        logger.removeAll()
    }

    private fun dropLines(): List<String> = reports.value.filterNot { it.contains(" failed: ") }

    private suspend fun reportsAfterFailing(vararg steps: Logger.Step): List<String> {
        val sink = Recorder(
            name = "narrow",
            onFailure = SinkFailure.Retry(backoff = 1.minutes),
            capacity = 1,
            drop = DropPolicy.Wait(20.milliseconds),
            failWith = { _, _ -> refused },
        )
        val installed = logger.addOrFail(sink)
        log.i { "fails" }
        eventually { installed.health.value.failures == 1L && installed.isAsleep }
        log.i { "fills" }
        logger.failAt = { if (it in steps) error("full") }
        log.i { "drops the first" }
        logger.failAt = null
        assertEquals(emptyList(), dropLines())

        logger.mend()

        eventually { dropLines().isNotEmpty() }
        return dropLines()
    }

    private val fullLine = "kern.logger: sink \"narrow\" drops entries: its queue of 1 is full"

    @Test
    fun `a first drop after a wait for room is reported by the next mend`() = runTest {
        assertEquals(listOf(fullLine), reportsAfterFailing(Logger.Step.REPORTING))
    }

    @Test
    fun `a first drop by a call that could not wait for room is reported by the next mend`() = runTest {
        assertEquals(listOf(fullLine), reportsAfterFailing(Logger.Step.WAITING, Logger.Step.REPORTING))
    }
}
