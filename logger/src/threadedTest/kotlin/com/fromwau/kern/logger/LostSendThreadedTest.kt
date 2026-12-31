package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import kotlin.coroutines.resume
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/** A send that breaks off, as where no thread can be had for its rest. */
class LostSendThreadedTest {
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
