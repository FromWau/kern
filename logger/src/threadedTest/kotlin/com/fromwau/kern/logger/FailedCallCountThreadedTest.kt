package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/** Every log call that fails is counted, on however many threads at once. */
class FailedCallCountThreadedTest {
    private class RanOut : Error("ran out")

    private val logger = testLogger()
    private val log = logger.tag("app")

    @AfterTest
    fun cleanup() {
        logger.failAt = null
        logger.removeAll()
    }

    @Test
    fun `log calls that fail on several threads at once are all counted`() = runTest {
        val installed = logger.addOrFail(Recorder())
        logger.failAt = { if (it == Logger.Step.BUILDING) throw RanOut() }
        val wentDown = mutableListOf<String>()

        withContext(Dispatchers.Default) {
            val reading = launch {
                var before = 0L
                while (isActive) {
                    val now = installed.health.value.dropped
                    if (now < before) wentDown += "$before to $now"
                    before = now
                }
            }
            List(THREADS) { launch { repeat(CALLS) { log.i { "fails" } } } }.joinAll()
            reading.cancelAndJoin()
        }

        logger.failAt = null
        assertEquals(emptyList(), wentDown)
        val all = THREADS * CALLS.toLong()
        assertEquals(all, installed.health.value.dropped)
        assertEquals(Err(FlushError.Lost(mapOf(installed.name to all), emptyMap())), logger.awaitFlushed())
    }

    private companion object {
        const val THREADS = 8
        const val CALLS = 3_000
    }
}
