package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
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

    @Test
    fun `health counts a failed log call though the logger fails as it counts it`() = runTest {
        val installed = logger.addOrFail(Recorder())
        failOnceAt(Logger.Step.OFFERING)
        log.i { "lost" }
        failOnceAt(Logger.Step.FOLDING)

        val _ = logger.awaitFlushed()

        eventually { installed.health.value.dropped >= 1 }
        assertLost(1, installed)
    }

    @Test
    fun `health counts what a full queue dropped though the logger fails as it counts it`() = runTest {
        val open = atomic(false)
        val installed = logger.addOrFail(
            Recorder(
                onFailure = SinkFailure.Retry(backoff = 2.milliseconds),
                capacity = 2,
                failWith = { _, _ -> refused.takeUnless { open.value } },
            ),
        )
        val isDue = atomic(true)
        installed.afterOverflowTaken = {
            if (isDue.compareAndSet(expect = true, update = false)) error("full")
        }

        repeat(10) { log.i { "entry $it" } }
        val _ = installed.health.value
        open.value = true
        val _ = logger.awaitFlushed()

        assertEquals(true, installed.lostInAll > 0, "nothing was dropped")
        assertLost(installed.lostInAll, installed)
    }
}
