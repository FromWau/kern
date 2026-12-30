package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import kotlin.coroutines.resume
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.time.Duration
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.runTest

/** A sink whose worker cannot go on with a send, as no thread can be had for it. */
class BrokenWorkerTest {
    @Test
    fun `a sink let go of in a send whose resume was refused is still in use`() = runTest {
        val isRefusing = atomic(false)
        val resumeSend = atomic<(() -> Unit)?>(null)
        val remote = SendRecorder(batch = 1, gather = Duration.ZERO) { _, _ ->
            suspendCancellableCoroutine { waiting -> resumeSend.value = { waiting.resume(Unit) } }
            null
        }
        val dispatchers = { FailingDispatcher({ isRefusing.value }) { throw Error(NO_MEMORY) } }
        val test = RunnerUnderTest(remote.sink, dispatchers = dispatchers)
        test.log("1")
        eventually { resumeSend.value != null }
        test.remove(moment)
        eventually { test.runner.state.value == SinkState.Done.Abandoned }

        isRefusing.value = true
        // The refusal is thrown to whoever resumes the send.
        val _ = runCatching { resumeSend.value?.invoke() }

        // A dispatcher may keep what it refused and run it later.
        assertFalse(test.runner.isOver)
    }
}
