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
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest

class InterruptedWaitJvmTest {
    private val logger = testLogger()
    private val release = CountDownLatch(1)

    @AfterTest
    fun cleanup() {
        release.countDown()
        logger.removeAll()
    }

    @Test
    fun `an interrupted thread stops waiting for room and keeps its interrupt`() = runTest {
        val sink = Recorder(
            capacity = 1,
            drop = DropPolicy.Wait(20.seconds),
            onWrite = { if (it.message == "first") release.await(20, TimeUnit.SECONDS) },
        )
        val installed = logger.addOrFail(sink)
        logger.tag("app").i { "first" }
        eventually { sink.attempts == 1 }
        logger.tag("app").i { "queued" }
        val keptInterrupt = AtomicBoolean()

        val waiting = thread {
            logger.tag("app").e { "error" }
            keptInterrupt.set(Thread.currentThread().isInterrupted)
        }
        waiting.join(200)
        assertTrue(waiting.isAlive, "the call did not wait")
        waiting.interrupt()
        waiting.join(5_000)

        assertFalse(waiting.isAlive, "the interrupted call went on waiting")
        assertTrue(keptInterrupt.get(), "the interrupt was cleared")
        assertEquals(1L, installed.health.value.dropped)
        release.countDown()
        eventually { sink.messages.contains("error") }
    }
}
