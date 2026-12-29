package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/** A send whose dispatch fails while it runs already, as on a dispatcher with several threads. */
class LostSendThreadedTest {
    /** Fails each dispatch of a send once that has begun. */
    private class FailingLateDispatcher : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            val beginning = (context[ContinuationInterceptor] as? InsideSink)?.takeIf { it.around == null }
            Dispatchers.Default.dispatch(context, block)
            if (beginning == null) return
            val limit = TimeSource.Monotonic.markNow() + 5.seconds
            while (beginning.around == null && limit.hasNotPassedNow()) {
                // Spins, as a dispatch cannot suspend.
            }
            throw Error(NO_MEMORY)
        }
    }

    @Test
    fun `a send that began before its dispatch failed is no failure`() = runTest {
        val sending = atomic(0)
        val overlaps = atomic(0)
        val remote = SendRecorder(
            onFailure = SinkFailure.Retry(1.milliseconds),
            batch = 1,
            gather = Duration.ZERO,
        ) { _, _ ->
            if (sending.incrementAndGet() > 1) overlaps.incrementAndGet()
            realDelay(5.milliseconds)
            sending.decrementAndGet()
            null
        }
        val test = RunnerUnderTest(remote.sink, dispatchers = { FailingLateDispatcher() })
        val messages = List(20) { "$it" }

        test.log(*messages.toTypedArray())

        eventually(timeout = 20.seconds) { remote.landed.size >= messages.size }
        assertEquals(messages, remote.sent.flatten().map { it.message })
        assertEquals(0, overlaps.value)
        assertEquals(0, test.health.failures)
    }

    @Test
    fun `a cancel handler of a send that broke off may wait for a configure as a flush ends a hold`() = runTest {
        val isRefusing = atomic(false)
        val logger = testLogger(
            dispatchers = { FailingDispatcher({ isRefusing.value }) { throw Error(NO_MEMORY) } },
        )
        val resumeSend = atomic<(() -> Unit)?>(null)
        val isHandled = atomic(false)
        val hasConfigured = atomic<Boolean?>(null)
        val remote = SendRecorder(batch = 1, gather = Duration.ZERO) { call, _ ->
            if (call > 1) return@SendRecorder null
            val _ = CoroutineScope(currentCoroutineContext()).launch(Dispatchers.Default) {
                suspendCancellableCoroutine<Unit> { waiting ->
                    waiting.invokeOnCancellation {
                        val isDone = Gate()
                        val _ = CoroutineScope(Dispatchers.Default).launch {
                            val _ = logger.configure { it }
                            isDone.open()
                        }
                        isDone.await(3.seconds)
                        hasConfigured.value = isDone.isOpen
                    }
                    isHandled.value = true
                }
            }
            suspendCancellableCoroutine { waiting -> resumeSend.value = { waiting.resume(Unit) } }
            null
        }
        val _ = logger.addOrFail(remote.sink)
        logger.tag("app").i { "breaks off" }
        eventually { resumeSend.value != null && isHandled.value }
        isRefusing.value = true
        val _ = runCatching { resumeSend.value?.invoke() }
        isRefusing.value = false
        logger.holdUntilConfigured()
        logger.tag("app").i { "held" }

        val _ = withContext(Dispatchers.Default) { logger.flush(5.seconds) }

        eventually { hasConfigured.value != null }
        assertEquals(true, hasConfigured.value)
        eventually { "held" in remote.landed }
        logger.removeAll()
    }
}
