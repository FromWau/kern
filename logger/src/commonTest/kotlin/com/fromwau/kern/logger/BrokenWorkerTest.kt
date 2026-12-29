package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import kotlin.coroutines.resume
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.runTest

/** A sink whose worker cannot go on with a send, as no thread can be had for it. */
class BrokenWorkerTest {
    private val isRefusing = atomic(false)

    private fun dispatcher(): CoroutineDispatcher = FailingDispatcher({ isRefusing.value }) { throw Error(NO_MEMORY) }

    /** Sends that each go on until [breakOff], after which its next piece never runs. */
    private inner class Hanging {
        private val resumeSend = atomic<(() -> Unit)?>(null)

        /** Whether the send waits to be resumed. */
        val isWaiting: Boolean
            get() = resumeSend.value != null

        val remote = SendRecorder(batch = 1, gather = Duration.ZERO) { _, _ ->
            suspendCancellableCoroutine { waiting ->
                resumeSend.value = { waiting.resume(Unit) }
            }
            null
        }

        /** Resumes the send while no thread can be had for it. */
        fun breakOff() {
            isRefusing.value = true
            try {
                resumeSend.value?.invoke()
            } catch (_: Throwable) {
                // What refused it, thrown to whoever resumes the send.
            }
            isRefusing.value = false
        }
    }

    @Test
    fun `a sink let go of in a send that can never return may be added again`() = runTest {
        val hanging = Hanging()
        val test = RunnerUnderTest(hanging.remote.sink, dispatchers = ::dispatcher)
        test.log("1")
        eventually { hanging.isWaiting }
        test.remove(moment)
        eventually { test.runner.isDead }
        assertFalse(test.runner.isOver)

        hanging.breakOff()

        assertTrue(test.runner.isOver)
        assertEquals(SinkState.Done.Abandoned, test.runner.state.value)
        assertEquals(0, hanging.remote.closes)
    }
}
