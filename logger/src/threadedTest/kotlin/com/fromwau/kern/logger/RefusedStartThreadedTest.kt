@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.eventually
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.CoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlin.time.measureTime
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/** A task that cannot start, as where no thread can be had, holds up nothing while standard error blocks. */
class RefusedStartThreadedTest {
    // Before the logger, which asks for a dispatcher as it is made.
    private val refusals = atomic(0)
    private val isRefusing = atomic(false)

    private val reports = Reports()
    private val logger = testLogger(reports, dispatchers = ::refusingDispatcher)
    private val sink = Recorder("kept")
    private val release = Gate()

    @AfterTest
    fun cleanup() {
        release.open()
        isRefusing.value = false
        logger.removeAll()
    }

    private fun refusingDispatcher(): CoroutineDispatcher {
        val behind = sinkDispatcher()
        return object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (!isRefusing.value) return behind.dispatch(context, block)
                refusals.incrementAndGet()
                error("no thread")
            }
        }
    }

    @OptIn(DelicateCoroutinesApi::class)
    private suspend fun assertEndsInTime(change: () -> Unit) {
        logger.configure { it.copy(onReport = { release.await(20.seconds) }) }.assertSuccess()
        isRefusing.value = true
        val _ = GlobalScope.launch(Dispatchers.Default) {
            change()
        }
        eventually { refusals.value > 0 }

        withContext(Dispatchers.Default) {
            val flush = TimeSource.Monotonic.measureTime { val _ = logger.flush(200.milliseconds) }
            val close = TimeSource.Monotonic.measureTime { val _ = logger.close(200.milliseconds) }
            assertTrue(flush < 2.seconds, "flush took $flush")
            assertTrue(close < 2.seconds, "close took $close")
        }
    }

    @Test
    fun `flush and close end in time after the worker of an added sink could not start`() = runTest {
        val _ = logger.addOrFail(sink)

        assertEndsInTime {
            val _ = logger.configureHere { it.copy(sinks = it.sinks + ConfiguredSink(Recorder("added"))) }
            logger.tag("app").i { "starts the worker" }
        }
    }

    @Test
    fun `flush and close end in time after the worker of a removed sink could not start`() = runTest {
        val _ = logger.addOrFail(sink)

        assertEndsInTime { logger.removeAll() }
    }

    @Test
    fun `a worker that cannot start is reported once and costs no entry`() = runTest {
        isRefusing.value = true
        val _ = logger.addOrFail(sink)
        val log = logger.tag("app")
        log.i { "1" }
        log.i { "2" }
        fun refused() = reports.filter { "a task of the logger failed" in it && "no thread" in it }
        eventually { refused().isNotEmpty() }
        isRefusing.value = false

        log.i { "3" }

        eventually { sink.messages == listOf("1", "2", "3") }
        assertEquals(1, refused().size, "$reports")
    }
}
