package com.fromwau.kern.logger

import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.test.support.eventually
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

/** The scope a sink sends in, which the coroutine library can fail to start or to end on a full heap. */
class SendScopeTest {
    private val logger = testLogger()
    private val log = logger.tag("app")

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    @Test
    fun `a sink goes on after a send whose scope never ends`() = runTest {
        val remote = SendRecorder(batch = 1, gather = Duration.ZERO) { call, _ ->
            if (call == 1) {
                val scope = currentCoroutineContext()[Job]!!
                // Has a child that never ends, and ends the scope early, so its own end then throws.
                val _ = CoroutineScope(currentCoroutineContext()).launch { suspendCoroutine<Unit> { } }
                @Suppress("UNCHECKED_CAST")
                (scope as Continuation<Unit>).resume(Unit)
            }
            null
        }
        val installed = logger.addOrFail(remote.sink)

        log.i { "first" }
        eventually { remote.sent.size == 1 }
        log.i { "second" }

        eventually { "second" in remote.landed }
        eventually { installed.queued == 0 }
        assertEquals(1, assertIs<FlushError.Lost>(logger.awaitFlushed().errorOrNull()).lost["remote"]?.count)
    }
}
