package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlin.time.measureTimedValue
import kotlinx.coroutines.test.runTest

/** What the idle time of a flush or close counts, on every platform. */
class IdleTest {
    private val logger = testLogger()
    private val log = logger.tag("app")

    // Shorter than all sends together, and long enough for a machine that stalls during one.
    private val idle = 600.milliseconds

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    @Test
    fun `a sink that sends slowly but gets answers is waited for`() = runTest {
        val remote = SendRecorder(batch = 1, gather = Duration.ZERO) { _, _ ->
            realDelay(100.milliseconds)
            null
        }
        val _ = logger.addOrFail(remote.sink)
        repeat(8) { log.i { "line $it" } }

        (val closed = value, val took = duration) =
            measureTimedValue { logger.awaitClosed(20.seconds, idle) }

        assertEquals(Ok(Unit), closed)
        assertEquals(8, remote.landed.size)
        assertTrue(took > idle, "took only $took, which shows nothing")
    }

    @Test
    fun `a server that answers each call by rejecting it is waited for`() = runTest {
        val remote = SendRecorder(batch = 1, gather = Duration.ZERO) { _, _ ->
            realDelay(100.milliseconds)
            SinkError.Rejected(Thrown(IllegalStateException("no")))
        }
        val _ = logger.addOrFail(remote.sink)
        repeat(8) { log.i { "line $it" } }

        val _ = logger.awaitFlushed(20.seconds, idle)

        // Without the logger's own warnings about the lines lost.
        assertEquals(8, remote.sentMessages.flatten().count { it.startsWith("line") })
    }

    @Test
    fun `a sink whose function skips one entry after the other is waited for`() = runTest {
        // Batches, so that all but the first entries are skipped within one, which takes longer than the idle time.
        val sink = BatchRecorder("audit")
        val _ = logger.addOrFail(sink) { entry ->
            val until = TimeSource.Monotonic.markNow() + 40.milliseconds
            while (until.hasNotPassedNow()) {}
            entry.takeIf { it.message == "audit" }
        }
        repeat(20) { log.i { "noise $it" } }
        log.i { "audit" }

        val closed = logger.awaitClosed(20.seconds, 500.milliseconds)

        assertEquals(Ok(Unit), closed)
        assertEquals(listOf("audit"), sink.batches.flatten().map { it.message })
    }

    @Test
    fun `a backoff before the next try is idle time`() = runTest {
        val sink = Recorder("failing", SinkFailure.Retry(10.minutes), failWith = { _, _ -> refused })
        val installed = logger.addOrFail(sink)
        log.i { "line" }
        eventually { sink.attempts == 1 }

        (val closed = value, val took = duration) =
            measureTimedValue { logger.awaitClosed(20.seconds, 100.milliseconds) }

        assertEquals(installed.closeFailed(SinkError.TimedOut(1)), closed)
        assertTrue(took < 10.seconds, "waited $took")
    }

    @Test
    fun `no idle time is no time at all`() = runTest {
        val sink = Recorder(
            "failing",
            SinkFailure.Retry(10.minutes),
            failWith = { attempt, _ -> refused.takeIf { attempt == 1 } },
        )
        val installed = logger.addOrFail(sink)
        log.i { "line" }
        eventually { sink.attempts == 1 && installed.isAsleep }

        assertEquals(installed.closeFailed(SinkError.TimedOut(1)), logger.awaitClosed(20.seconds, Duration.ZERO))

        assertEquals(emptyList(), sink.messages.filter { it == "line" })
    }
}
