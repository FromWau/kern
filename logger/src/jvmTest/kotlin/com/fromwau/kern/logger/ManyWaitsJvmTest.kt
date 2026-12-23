package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking

/** However many callers wait, it takes a few threads and none of them returns late. */
class ManyWaitsJvmTest {
    private val logger = testLogger()
    private val release = Gate()

    @AfterTest
    fun cleanup() {
        release.open()
        logger.removeAll()
    }

    @Test
    fun `a thousand flushes of a hanging sink take a few threads and end in time`() {
        val _ = logger.addOrFail(LogSink("hangs") { _, _ -> Ok(Unit).also { release.await(20.seconds) } })
        logger.tag("app").i { "one" }
        val before = Thread.activeCount()
        val start = TimeSource.Monotonic.markNow()

        (val flushed = first, val most = second) = runBlocking(Dispatchers.Default) {
            val flushes = List(1_000) { async { logger.awaitFlushed(1.seconds) to start.elapsedNow() } }
            var most = 0
            while (flushes.any { it.isActive }) {
                most = maxOf(most, Thread.activeCount())
                delay(5.milliseconds)
            }
            flushes.awaitAll() to most
        }

        val pending = Ok(Flushed.StillQueued(mapOf("hangs" to Pending.TimedOut(1))))
        assertEquals(setOf(pending), flushed.map { it.first }.toSet<Any>())
        assertTrue(most - before < 200, "${most - before} more threads")
        assertTrue(flushed.maxOf { it.second } < 4.seconds, "${flushed.maxOf { it.second }}")
    }
}
