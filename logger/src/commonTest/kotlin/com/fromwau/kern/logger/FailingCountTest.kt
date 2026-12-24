package com.fromwau.kern.logger

import com.fromwau.kern.result.ResultError
import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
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

    /** Rejects the bad entries of a call and takes the others, and has the logger fail as it counts that. */
    private fun rejectBad(entries: List<LogEntry>): SinkError? {
        val bad = entries.filter { it.message == "bad" }.ifEmpty { return null }
        failOnceAt(Logger.Step.FAILED)
        return SinkError.Rejected(ForTest, bad)
    }

    private data object ForTest : ResultError

    @Test
    fun `a batch of which some entries were rejected loses only those though the logger fails right after`() = runTest {
        val isOpen = atomic(false)
        // Refuses the first entry until the others wait behind it, so they come in one batch.
        val sink = BatchRecorder(
            onFailure = SinkFailure.Retry(1.minutes),
            failWith = { _, batch -> if (isOpen.value) rejectBad(batch) else refused },
        )
        val installed = logger.addOrFail(sink)
        log.i { "first" }
        eventually { sink.calls > 0 }
        listOf("good 1", "bad", "good 2").forEach { log.i { it } }
        isOpen.value = true

        val _ = logger.awaitFlushed()

        assertLost(1, installed)
    }

    @Test
    fun `a send of which some entries were rejected loses only those though the logger fails right after`() =
        rejectOneOfThree(lostBefore = 0)

    @Test
    fun `a send of a warning and entries of which some were rejected loses only those`() =
        rejectOneOfThree(lostBefore = 2)

    private fun rejectOneOfThree(lostBefore: Long) = runTest {
        val remote = SendRecorder(batch = 5, onSend = { _, entries -> rejectBad(entries) })
        val installed = logger.addOrFail(remote.sink)

        listOf("good 1", "bad", "good 2").forEach { log.i { it } }
        // Leaves a warning, which goes out in the same call, as the entries before it still wait for more to come.
        if (lostBefore > 0) installed.lose(lostBefore)
        val _ = logger.awaitFlushed()

        assertEquals(if (lostBefore > 0) 4 else 3, remote.sent.first().size)
        assertLost(lostBefore + 1, installed)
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
