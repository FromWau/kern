package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.becomesTrue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking

/** However many callers wait, one thread stays for them and none of them returns late. */
class ManyWaitsJvmTest {
    private val logger = testLogger()
    private val release = Gate()

    @AfterTest
    fun cleanup() {
        release.open()
        logger.removeAll()
    }

    /** How many threads serve waits, and not those that have done so and wait for other work for a while. */
    private fun servingThreads(): Int = Thread.getAllStackTraces().values.count { frames ->
        frames.any { it.className == Waiter::class.java.name && it.methodName == "serve" }
    }

    @Test
    fun `a thousand flushes of a hanging sink leave one thread waiting for them and end in time`() {
        val _ = logger.addOrFail(LogSink("hangs") { _, _ -> Ok(Unit).also { release.await(60.seconds) } })
        logger.tag("app").i { "one" }
        val begun = AtomicInteger()
        val start = TimeSource.Monotonic.markNow()

        val flushed = runBlocking(Dispatchers.Default) {
            val flushes = List(1_000) {
                async {
                    begun.incrementAndGet()
                    logger.awaitFlushed(5.seconds) to start.elapsedNow()
                }
            }
            // Each brings a thread that takes over from the one before, so how many there are at first is up to the
            // system's scheduler.
            val isServedByOne = becomesTrue(4.seconds) { begun.get() == flushes.size && servingThreads() == 1 }
            assertTrue(isServedByOne, "${servingThreads()} threads for ${begun.get()} flushes")
            flushes.awaitAll()
        }

        val pending = Ok(Flushed.StillQueued(mapOf("hangs" to Pending.TimedOut(1))))
        assertEquals(setOf(pending), flushed.map { it.first }.toSet<Any>())
        assertTrue(flushed.maxOf { it.second } < 8.seconds, "${flushed.maxOf { it.second }}")
    }
}
