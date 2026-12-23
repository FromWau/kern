package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertSame
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.runTest

/** The watch over a removed sink, which lets go of it once a call hangs. */
class StallWatchTest {
    private val logger = testLogger(retireTimeout = 5.seconds)
    private val isOpen = CompletableDeferred<Unit>()

    @AfterTest
    fun cleanup() {
        val _ = isOpen.complete(Unit)
        isHoldingWorkers.value = false
        isHoldingWatches.value = false
        logger.removeAll()
    }

    private class Held(val isOfWatch: Boolean, val behind: CoroutineDispatcher, val block: Runnable)

    private val isHoldingWorkers = atomic(false)
    private val isHoldingWatches = atomic(false)
    private val held = atomic(emptyList<Held>())

    private inner class Holding(private val behind: CoroutineDispatcher) : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            val isOfWatch = context[ContinuationInterceptor] === this
            val isHeld = if (isOfWatch) isHoldingWatches.value else isHoldingWorkers.value
            if (isHeld) held.update { it + Held(isOfWatch, behind, block) } else behind.dispatch(context, block)
        }
    }

    /** Runs the one piece of a watch that is held. */
    private fun runHeldWatch() = takeHeldWatch().run()

    private fun takeHeldWatch(): Runnable {
        val piece = held.value.single { it.isOfWatch }
        held.update { it - piece }
        return piece.block
    }

    @Test
    fun `a call into a sink removed twice wakes the watch of the last removal`() = runTest {
        logger.workerDispatcher = { Holding(sinkDispatcher()) }
        val isHanging = atomic(false)
        val remote = SendRecorder(
            onFailure = SinkFailure.Retry(10.minutes),
            batch = 1,
            gather = Duration.ZERO,
        ) { _, _ ->
            if (isHanging.value) isOpen.await()
            if (isHanging.value) null else refused
        }
        val installed = logger.addOrFail(remote.sink)
        logger.tag("app").i { "retried" }
        eventually { installed.isAsleep && installed.health.value.failures == 1L }

        isHoldingWorkers.value = true
        isHoldingWatches.value = true
        logger.removeOrFail(remote.sink)
        runHeldWatch()
        assertSame(installed, logger.addOrFail(remote.sink))
        val lateEndOfFirst = takeHeldWatch()
        logger.removeOrFail(remote.sink)
        runHeldWatch()
        lateEndOfFirst.run()
        isHanging.value = true
        isHoldingWorkers.value = false
        held.value.forEach { it.behind.dispatch(EmptyCoroutineContext, it.block) }
        held.value = emptyList()

        eventually { remote.sent.size > 1 }
        eventually { held.value.any { it.isOfWatch } }
    }
}
