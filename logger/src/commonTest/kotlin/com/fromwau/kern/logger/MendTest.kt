package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.test.runTest

/** A mend, which a full queue of any sink asks for, changes nothing about when the other sinks are called. */
class MendTest {
    private val logger = testLogger()
    private val log = logger.tag("app")

    @AfterTest
    fun cleanup() {
        logger.failAt = null
        logger.removeAll()
    }

    @Test
    fun `mends do not begin a gather time again`() = runTest {
        val remote = SendRecorder(gather = 200.milliseconds)
        val _ = logger.addOrFail(remote.sink)
        log.i { "one" }

        var mends = 0
        while (remote.sent.isEmpty() && mends++ < 20) {
            logger.mend()
            realDelay(50.milliseconds)
        }

        assertEquals(listOf(listOf("one")), remote.sentMessages)
    }

    @Test
    fun `an entry gathers its whole time again after one that was sent despite mends`() = runTest {
        val remote = SendRecorder(gather = 1.minutes)
        val installed = logger.addOrFail(remote.sink)
        log.i { "one" }
        logger.mend()
        val _ = logger.awaitFlushed()
        log.i { "two" }
        logger.mend()
        realDelay(50.milliseconds)

        assertEquals(listOf(listOf("one")), remote.sentMessages)
        assertEquals(1, installed.queued)
    }

    @Test
    fun `mends do not cut a backoff short and a flush does`() = runTest {
        val sink = Recorder(onFailure = SinkFailure.Retry(1.minutes), failWith = { _, _ -> refused })
        val installed = logger.addOrFail(sink)
        log.i { "one" }
        eventually { installed.health.value.failures == 1L && installed.isAsleep }

        repeat(5) {
            logger.mend()
            realDelay(20.milliseconds)
        }

        assertEquals(1, sink.attempts)
        val _ = logger.awaitFlushed()
        assertEquals(2, sink.attempts)
    }

    @Test
    fun `mends do not make a backoff longer`() = runTest {
        val sink = Recorder(
            onFailure = SinkFailure.Retry(200.milliseconds),
            failWith = { attempt, _ -> refused.takeIf { attempt == 1 } },
        )
        val _ = logger.addOrFail(sink)
        log.i { "one" }

        var mends = 0
        while (sink.messages.isEmpty() && mends++ < 20) {
            logger.mend()
            realDelay(50.milliseconds)
        }

        assertEquals(listOf("one"), sink.messages)
    }

    @Test
    fun `a sink whose mend fails keeps no other from being mended`() = runTest {
        val recorders = List(3) { Recorder("sink $it") }
        val sinks = recorders.map { logger.addOrFail(it) }
        // A worker counts as asleep before it first runs too, and one in its first round is woken rather than replaced.
        log.i { "one" }
        eventually { recorders.all { it.messages == listOf("one") } && sinks.all { it.isAsleep } }
        val replaced = atomic(0)
        logger.failAt = { if (it == Logger.Step.REPLACING && replaced.incrementAndGet() == 1) error("full") }

        logger.mend()

        assertEquals(3, replaced.value)
        assertEquals(true, logger.isMendDue)
    }

    @Test
    fun `a close whose wake-up failed once still has the queue written during a long backoff`() = runTest {
        val sink = Recorder(
            onFailure = SinkFailure.Retry(10.minutes),
            failWith = { attempt, _ -> refused.takeIf { attempt == 1 } },
        )
        val installed = logger.addOrFail(sink)
        logger.tag("app").i { "queued" }
        eventually { sink.attempts == 1 && installed.isAsleep }
        val mends = atomic(0)
        logger.failAt = { if (it == Logger.Step.MENDING && mends.incrementAndGet() == 1) error("full") }

        val _ = logger.awaitClosed(30.seconds)

        assertEquals(listOf("queued") to 0L, sink.messages to installed.health.value.dropped)
    }

    @Test
    fun `a flush tries a failing write once though a log call failed for another sink`() = runTest {
        // Whether the retry is over before the flush looks for a due mend is chance.
        repeat(20) { round ->
            val rounds = testLogger()
            val failing = Recorder("failing", SinkFailure.Retry(10.minutes), failWith = { _, _ -> refused })
            val installed = rounds.addOrFail(failing)
            val other = rounds.addOrFail(Recorder("other"))
            rounds.tag("app").i { "queued" }
            eventually { failing.attempts == 1 && installed.isAsleep }
            other.countFailed(time = null, IllegalStateException("full"))

            val _ = rounds.awaitFlushed(30.seconds)
            eventually { installed.isAsleep }

            assertEquals(2, failing.attempts, "round $round")
            rounds.removeAll()
        }
    }
}
