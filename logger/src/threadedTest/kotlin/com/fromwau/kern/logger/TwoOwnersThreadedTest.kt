// Place: logger/src/threadedTest/kotlin/com/fromwau/kern/logger/TwoOwnersThreadedTest.kt
// Task: ./gradlew :logger:jvmTest --tests 'com.fromwau.kern.logger.TwoOwnersThreadedTest' (also :logger:linuxX64Test)
package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.becomesTrue
import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

/** A send whose resume was refused goes on all the same once its dispatcher gets another task. */
class TwoOwnersThreadedTest {
    private val isRefusing = atomic(false)

    /** Keeps what it refuses for the next dispatch, as SinkDispatcher and a limitedParallelism view both do. */
    private inner class KeepingDispatcher : CoroutineDispatcher() {
        private val behind = sinkDispatcher()
        private val kept = atomic<Runnable?>(null)

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (isRefusing.value) {
                kept.value = block
                throw Error(NO_MEMORY)
            }
            kept.getAndSet(null)?.let { behind.dispatch(context, it) }
            behind.dispatch(context, block)
        }
    }

    @Test
    fun `a sink added again gets no call beside the send it was let go of in`() = runTest {
        val logger = testLogger(retireTimeout = 100.milliseconds, dispatchers = { KeepingDispatcher() })
        val resumeSend = atomic<(() -> Unit)?>(null)
        val resumeChild = atomic<(() -> Unit)?>(null)
        val inside = atomic(0)
        val overlaps = atomic(0)
        val release = Gate()
        val remote = SendRecorder(batch = 1, gather = Duration.ZERO, timeout = 100.milliseconds) { call, _ ->
            if (call == 1) {
                val _ = CoroutineScope(currentCoroutineContext()).launch {
                    suspendCoroutine<Unit> { waiting -> resumeChild.value = { waiting.resume(Unit) } }
                }
                suspendCoroutine<Unit> { waiting -> resumeSend.value = { waiting.resume(Unit) } }
            }
            if (inside.incrementAndGet() > 1) {
                val _ = overlaps.incrementAndGet()
            }
            if (call == 1) release.await(5.seconds)
            val _ = inside.decrementAndGet()
            null
        }
        val old = logger.addOrFail(remote.sink)
        logger.tag("app").i { "old" }
        eventually { resumeSend.value != null && resumeChild.value != null }
        logger.removeOrFail(remote.sink)
        eventually { old.state.value == SinkState.Done.Abandoned }

        isRefusing.value = true
        val _ = runCatching { resumeSend.value?.invoke() }
        isRefusing.value = false
        val again = logger.configureHere { it.copy(sinks = listOf(ConfiguredSink(remote.sink, allLevels))) }
        // The child of the first send goes on, and with its task the one that was refused.
        resumeChild.value?.invoke()
        val _ = becomesTrue(1.seconds) { inside.value == 1 }

        // Refused as still in use is right too, and then nothing can overlap.
        if (again == Ok(Unit)) {
            logger.tag("app").i { "new" }
            eventually { remote.sent.size == 2 }
        }
        release.open()
        realDelay(300.milliseconds)

        val closesUnderNewOwner = if (again == Ok(Unit)) remote.closes else 0
        assertEquals("0 overlaps, 0 closes", "${overlaps.value} overlaps, $closesUnderNewOwner closes")
        logger.removeAll()
    }
}
