package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import kotlin.coroutines.Continuation
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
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
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
    }

    /** Fails the first piece of the first send with [fail]. */
    private fun failFirstPiece(fail: (CoroutineContext) -> Unit) {
        val isDue = atomic(true)
        logger.workerDispatcher = {
            val behind = sinkDispatcher()
            object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    val interceptor = context[ContinuationInterceptor]
                    val isSend = interceptor is StoppableDispatcher && interceptor !is WorkerDispatcher
                    if (isSend && isDue.compareAndSet(expect = true, update = false)) {
                        fail(context)
                    } else {
                        behind.dispatch(context, block)
                    }
                }
            }
        }
    }

    @Test
    fun `a sink goes on after a send that stopped before it began`() = runTest {
        failFirstPiece { it[CoroutineExceptionHandler]!!.handleException(it, Error("stopped for a test")) }
        val remote = SendRecorder(batch = 1, gather = Duration.ZERO)
        val installed = logger.addOrFail(remote.sink)

        log.i { "lost" }
        eventually { installed.health.value.dropped == 1L }
        log.i { "after" }

        eventually { "after" in remote.landed && installed.queued == 0 }
        assertFalse("lost" in remote.landed)
    }

    @Test
    fun `a send that cannot be started is tried again`() = runTest {
        failFirstPiece { error("for a test") }
        val remote = SendRecorder(onFailure = SinkFailure.Retry(1.milliseconds), batch = 1, gather = Duration.ZERO)
        val installed = logger.addOrFail(remote.sink)

        log.i { "retried" }

        eventually { "retried" in remote.landed && installed.queued == 0 }
        assertEquals(0, installed.health.value.dropped)
    }
}
