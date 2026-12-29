@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.logger

import kotlin.coroutines.EmptyCoroutineContext
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.runTest

private fun countTimers(): Unit = js(
    """{
        const real = globalThis.setTimeout;
        globalThis.kernSetTimeout = real;
        globalThis.kernTimers = 0;
        globalThis.setTimeout = function (task, millis) {
            if (!millis) globalThis.kernTimers++;
            return real.apply(this, arguments);
        };
    }""",
)

private fun timersWithoutDelay(): Int = js("globalThis.kernTimers")

private fun countNoTimers(): Unit = js("{ globalThis.setTimeout = globalThis.kernSetTimeout; }")

private fun afterOneMillisecond(task: () -> Unit): Unit = js("{ globalThis.kernSetTimeout(() => task(), 1); }")

class TurnDispatcherNodeTest {
    @BeforeTest
    fun setUp() = countTimers()

    @AfterTest
    fun cleanup() = countNoTimers()

    // On Windows a timer takes a tick of about 16 ms, whatever its delay.
    @Test
    fun `many tasks in a row wait for no timer`() = runTest {
        val ran = mutableListOf<Int>()
        val hasEnded = CompletableDeferred<Unit>()

        repeat(1_000) { index -> TurnDispatcher.dispatch(EmptyCoroutineContext, Runnable { ran += index }) }
        TurnDispatcher.dispatch(EmptyCoroutineContext, Runnable { val _ = hasEnded.complete(Unit) })
        hasEnded.await()

        assertEquals((0..<1_000).toList(), ran)
        assertEquals(0, timersWithoutDelay())
    }

    @Test
    fun `a timer that is due gets a turn between tasks that never end`() = runTest {
        val hasEnded = CompletableDeferred<Unit>()
        val end = TimeSource.Monotonic.markNow() + 1.seconds
        var isDue = false
        afterOneMillisecond { isDue = true }

        fun goOn() {
            if (isDue || end.hasPassedNow()) {
                val _ = hasEnded.complete(Unit)
            } else {
                TurnDispatcher.dispatch(EmptyCoroutineContext, Runnable(::goOn))
            }
        }
        goOn()
        hasEnded.await()

        assertTrue(isDue)
    }
}
