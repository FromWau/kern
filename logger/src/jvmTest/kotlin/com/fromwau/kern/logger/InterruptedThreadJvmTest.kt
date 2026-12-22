package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue
import kotlinx.coroutines.test.runTest

class InterruptedThreadJvmTest {
    private val logger = testLogger()
    private val started = CountDownLatch(1)
    private val release = CountDownLatch(1)

    @AfterTest
    fun cleanup() {
        val _ = Thread.interrupted()
        release.countDown()
        logger.removeAll()
    }

    /** A sink stuck in its first write until [release], with [queued] entries logged to it. */
    private fun stuckSink(queued: Int): InstalledSink {
        val installed = logger.addOrFail(
            Recorder(
                name = "stuck",
                onWrite = {
                    started.countDown()
                    val _ = release.await(10, TimeUnit.SECONDS)
                },
            ),
        )
        repeat(queued) { logger.tag("app").i { "entry $it" } }
        assertTrue(started.await(5, TimeUnit.SECONDS), "the sink never started writing")
        return installed
    }

    /** Interrupts the calling thread, lets the sink go on after a moment, and runs [block]. */
    private fun <T> interruptedWhileTheSinkIsStuck(block: () -> T): T {
        val releasing = thread {
            Thread.sleep(100)
            release.countDown()
        }
        Thread.currentThread().interrupt()
        return try {
            block()
        } finally {
            assertTrue(Thread.interrupted(), "the thread's interrupt was cleared")
            releasing.join()
        }
    }

    @Test
    fun `flush on an interrupted thread waits for the queue and keeps the interrupt`() {
        val _ = stuckSink(queued = 3)

        val flushed = interruptedWhileTheSinkIsStuck { logger.flush() }

        assertEquals(Ok(Flushed.FullyWritten), flushed)
    }

    @Test
    fun `close on an interrupted thread waits for the queue and keeps the interrupt`() {
        val installed = stuckSink(queued = 3)

        val closed = interruptedWhileTheSinkIsStuck { logger.close() }

        assertEquals(Ok(Unit), closed)
        assertEquals(0L, installed.health.value.dropped)
    }

    @Test
    fun `a sink's close on an interrupted thread waits for the queue and keeps the interrupt`() {
        val installed = stuckSink(queued = 3)

        val closed = interruptedWhileTheSinkIsStuck { installed.close() }

        assertEquals(Ok(Unit), closed)
        assertEquals(0L, installed.health.value.dropped)
    }

    @Test
    fun `a flush interrupted again and again while it waits goes on waiting and keeps the interrupt`() {
        val _ = stuckSink(queued = 3)
        val flushing = Thread.currentThread()
        val interrupting = thread {
            repeat(20) {
                flushing.interrupt()
                Thread.sleep(5)
            }
            release.countDown()
        }

        val flushed = logger.flush()

        assertTrue(Thread.interrupted(), "the thread's interrupt was cleared")
        interrupting.join()
        assertEquals(Ok(Flushed.FullyWritten), flushed)
    }

    @Test
    fun `a flush interrupted while it waits still ends at its timeout`() {
        val installed = stuckSink(queued = 2)
        val flushing = Thread.currentThread()
        val done = AtomicBoolean(false)
        val interrupting = thread {
            while (!done.get()) {
                flushing.interrupt()
                Thread.sleep(20)
            }
        }

        (val flushed = value, val took = duration) = measureTimedValue { logger.flush(300.milliseconds) }
        val keptInterrupt = Thread.interrupted()
        done.set(true)
        // A join here could be interrupted itself.
        while (interrupting.isAlive) Thread.onSpinWait()

        assertTrue(keptInterrupt, "the thread's interrupt was cleared")
        assertEquals(Ok(Flushed.StillQueued(mapOf(installed.name to Pending.TimedOut(2)))), flushed)
        assertTrue(took in 250.milliseconds..3.seconds, "the flush took $took")
    }

    @Test
    fun `a close on an interrupted thread drops what is queued only at its timeout`() = runTest {
        val installed = stuckSink(queued = 2)

        Thread.currentThread().interrupt()
        (val closed = value, val took = duration) = measureTimedValue { logger.close(300.milliseconds) }

        assertTrue(Thread.interrupted(), "the thread's interrupt was cleared")
        assertEquals(installed.closeFailed(SinkError.TimedOut(2)), closed)
        assertTrue(took >= 250.milliseconds, "the close took $took")
        release.countDown()
        eventually { installed.queued == 0 }
        assertEquals(1L, installed.health.value.dropped)
    }

    @Test
    fun `an interrupt that ends the message block stays set and the entry is logged`() {
        val sink = Recorder()
        val _ = logger.addOrFail(sink)
        Thread.currentThread().interrupt()

        logger.tag("app").i {
            Thread.sleep(10_000)
            "never built"
        }

        assertTrue(Thread.interrupted(), "the interrupt is lost")
        val _ = logger.flush()
        assertEquals("<message threw InterruptedException>", sink.messages.last())
    }

    @Test
    fun `an interrupt that ends the reading of the fields stays set`() {
        val _ = logger.addOrFail(Recorder())
        val fields = object : AbstractMap<String, Any?>() {
            override val entries: Set<Map.Entry<String, Any?>>
                get() = throw InterruptedException()
        }

        logger.log("app", LogLevel.INFO, fields = fields) { "entry" }

        assertTrue(Thread.interrupted(), "the interrupt is lost")
    }
}
