package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import kotlin.coroutines.CoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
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
    private val reports = mutableListOf<String>()
    private val logger = testLogger(reports)
    private val sink = Recorder("kept")
    private val release = Gate()

    @AfterTest
    fun cleanup() {
        release.open()
        logger.workerDispatcher = ::sinkDispatcher
        logger.removeAll()
    }

    private val refusals = atomic(0)

    private fun refuseToStart() {
        logger.workerDispatcher = {
            object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    refusals.incrementAndGet()
                    error("no thread")
                }
            }
        }
    }

    @OptIn(DelicateCoroutinesApi::class)
    private suspend fun assertEndsInTime(change: () -> Unit) {
        refuseToStart()
        logger.report = { release.await(20.seconds) }
        val _ = GlobalScope.launch(Dispatchers.Default) {
            try {
                change()
            } catch (_: Throwable) {
                // What the caller of a configure that finds no thread gets is not what this is about.
            }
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

        assertEndsInTime { val _ = logger.configure { it.copy(sinks = it.sinks + ConfiguredSink(Recorder("added"))) } }
    }

    @Test
    fun `flush and close end in time after the stall watch of a removed sink could not start`() = runTest {
        val _ = logger.addOrFail(sink)

        assertEndsInTime { logger.removeAll() }
    }

    @Test
    fun `the next task to run reports one that could not start`() = runTest {
        refuseToStart()
        val _ = assertFails { logger.addOrFail(sink) }
        assertEquals(emptyList(), reports)

        logger.workerDispatcher = ::sinkDispatcher
        val _ = logger.addOrFail(sink)

        eventually { reports.any { "a task of the logger failed" in it && "no thread" in it } }
    }

    @Test
    fun `a sink writes while the report of a task that could not start blocks`() = runTest {
        refuseToStart()
        val _ = assertFails { logger.addOrFail(sink) }
        val isReporting = atomic(false)
        logger.report = {
            isReporting.value = true
            release.await(20.seconds)
        }
        logger.workerDispatcher = ::sinkDispatcher
        val _ = logger.addOrFail(sink)
        eventually { isReporting.value }

        logger.tag("app").i { "written" }

        eventually { sink.messages == listOf("written") }
    }
}
