package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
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
        logger.failAt = null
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

    private val isHanging = atomic(false)
    private val remote = SendRecorder(
        onFailure = SinkFailure.Retry(10.minutes),
        batch = 1,
        gather = Duration.ZERO,
    ) { _, _ ->
        if (isHanging.value) isOpen.await()
        if (isHanging.value) null else refused
    }

    /** Adds [remote] with an entry that waits for its retry, and holds every piece from then on. */
    private suspend fun addRetrying(): InstalledSink {
        logger.workerDispatcher = { Holding(sinkDispatcher()) }
        val installed = logger.addOrFail(remote.sink)
        logger.tag("app").i { "retried" }
        eventually { installed.isAsleep && installed.health.value.failures == 1L }
        isHoldingWorkers.value = true
        isHoldingWatches.value = true
        return installed
    }

    /** Has the worker of the removed [remote] send again, in a call that hangs, and waits for the watch to wake. */
    private suspend fun assertHangingCallWakesWatch() {
        isHanging.value = true
        isHoldingWorkers.value = false
        // Taken first, since the watch is held here as soon as one of them runs.
        held.getAndSet(emptyList()).forEach { it.behind.dispatch(EmptyCoroutineContext, it.block) }

        eventually { remote.sent.size > 1 }
        eventually { held.value.any { it.isOfWatch } }
    }

    @Test
    fun `a call into a sink removed twice wakes the watch of the last removal`() = runTest {
        val installed = addRetrying()
        logger.removeOrFail(remote.sink)
        runHeldWatch()
        assertSame(installed, logger.addOrFail(remote.sink))
        val lateEndOfFirst = takeHeldWatch()
        logger.removeOrFail(remote.sink)
        runHeldWatch()
        lateEndOfFirst.run()

        assertHangingCallWakesWatch()
    }

    @Test
    fun `a watch whose wait failed looks again and is woken by the next call`() = runTest {
        val _ = addRetrying()
        val looks = atomic(0)
        logger.failAt = { if (it == Logger.Step.WATCHING && looks.incrementAndGet() == 1) error("full") }
        logger.removeOrFail(remote.sink)
        val removed = TimeSource.Monotonic.markNow()
        eventually {
            if (held.value.any { it.isOfWatch }) runHeldWatch()
            looks.value == 2
        }
        // Less than the pause, as a timer may fire a little early. Without one the watch would spin on a full heap.
        assertTrue(removed.elapsedNow() > 50.milliseconds)

        assertHangingCallWakesWatch()
    }
}
