package com.fromwau.kern.logger

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.test.runTest

/** Counting that fails halfway, as on a full heap, counts nothing twice and leaves nothing out. */
class FailingCountTest {
    private val logger = testLogger()
    private val log = logger.tag("app")

    @AfterTest
    fun cleanup() {
        logger.failAt = null
        logger.removeAll()
    }

    /** Has the logger fail once, the next time it gets to [step]. */
    private fun failOnceAt(step: Logger.Step) {
        val isDue = atomic(true)
        logger.failAt = { if (it == step && isDue.compareAndSet(expect = true, update = false)) error("full") }
    }

    private fun assertLost(count: Long, installed: InstalledSink) {
        assertEquals(count, installed.lostInAll)
        assertEquals(count, installed.health.value.dropped)
    }

    @Test
    fun `a line that was written is not lost though the logger fails right after`() = runTest {
        for (sink in listOf(Recorder("one"), BatchRecorder(name = "batches"))) {
            val installed = logger.addOrFail(sink)
            failOnceAt(Logger.Step.WROTE)

            log.i { "one" }
            val _ = logger.awaitFlushed()

            assertLost(0, installed)
            logger.removeOrFail(sink)
        }
    }
}
