package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.test.runTest

class InterruptedWaitJvmTest {
    private val logger = testLogger()
    private val release = CountDownLatch(1)

    @AfterTest
    fun cleanup() {
        release.countDown()
        logger.removeAll()
    }

    /** Holds the sink in its first write until [release], with one more entry filling its queue. */
    private suspend fun fullSink(max: Duration): Recorder {
        val sink = Recorder(
            capacity = 1,
            drop = DropPolicy.Wait(max),
            onWrite = { if (it.message == "first") release.await(20, TimeUnit.SECONDS) },
        )
        val _ = logger.addOrFail(sink)
        logger.tag("app").i { "first" }
        eventually { sink.attempts == 1 }
        logger.tag("app").i { "queued" }
        return sink
    }

    @Test
    fun `a log call interrupted while it waits goes on waiting and keeps the interrupt`() = runTest {
        val sink = fullSink(max = 20.seconds)
        val keptInterrupt = AtomicBoolean()

        val waiting = thread {
            logger.tag("app").i { "last" }
            keptInterrupt.set(Thread.currentThread().isInterrupted)
        }
        eventually { waiting.state == Thread.State.TIMED_WAITING }
        waiting.interrupt()
        waiting.join(200)
        assertTrue(waiting.isAlive, "the interrupt ended the wait")
        release.countDown()
        waiting.join(5_000)

        assertFalse(waiting.isAlive, "the call went on waiting with room in the queue")
        assertTrue(keptInterrupt.get(), "the interrupt was cleared")
        eventually { sink.messages == listOf("first", "queued", "last") }
    }

    @Test
    fun `an interrupted thread gets every line written and keeps its interrupt`() = runTest {
        val sink = Recorder(capacity = 10, drop = DropPolicy.Wait(20.seconds), onWrite = { Thread.sleep(1) })
        val installed = logger.addOrFail(sink)
        val keptInterrupt = AtomicBoolean()

        val stopping = thread {
            Thread.currentThread().interrupt()
            repeat(200) { logger.tag("app").i { "$it" } }
            keptInterrupt.set(Thread.currentThread().isInterrupted)
        }
        stopping.join(20_000)

        assertFalse(stopping.isAlive, "the calls did not end")
        assertTrue(keptInterrupt.get(), "the interrupt was cleared")
        eventually { sink.messages == List(200) { "$it" } }
        assertEquals(0L, installed.health.value.dropped)
    }

    @Test
    fun `a log call interrupted again and again still ends at its max`() = runTest {
        val sink = fullSink(max = 300.milliseconds)
        val keptInterrupt = AtomicBoolean()

        val waiting = thread {
            logger.tag("app").e { "error" }
            keptInterrupt.set(Thread.currentThread().isInterrupted)
        }
        val limit = TimeSource.Monotonic.markNow() + 10.seconds
        while (waiting.isAlive && limit.hasNotPassedNow()) {
            waiting.interrupt()
            Thread.sleep(1)
        }

        assertFalse(waiting.isAlive, "the call waited past its max")
        assertTrue(keptInterrupt.get(), "the interrupt was cleared")
        release.countDown()
        eventually { sink.messages.contains("error") }
    }
}
