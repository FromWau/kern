package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.coroutines.resume
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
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

    @Test
    fun `an entry logged while a send that the library cancelled still begins is written without a further call`() = runTest {
        val isCancelled = atomic(false)
        val isLogged = Gate()
        val remote = SendRecorder(batch = 1, gather = Duration.ZERO) { call, _ ->
            if (call == 1) {
                generateSequence(currentCoroutineContext()[Job]) { it.parent }.last().cancel()
                isCancelled.value = true
                isLogged.await(3.seconds)
                withContext(NonCancellable) { awaitCancellation() }
            }
            null
        }
        val test = RunnerUnderTest(remote.sink)
        test.log("1")
        eventually { isCancelled.value }

        test.log("2")
        isLogged.open()

        eventually { "2" in remote.landed }
        assertEquals(mapOf(DropCause.FAILED to 1L), test.health.droppedBy)
    }

    @Test
    fun `a sink goes on whichever dispatch of a send fails`() = runTest {
        repeat(8) { failing ->
            val dispatches = atomic(0)
            val remote = SendRecorder(batch = 1, gather = Duration.ZERO) { _, _ ->
                repeat(2) { realDelay(1.milliseconds) }
                null
            }
            val test = RunnerUnderTest(remote.sink) {
                FailingDispatcher({ dispatches.incrementAndGet() == failing + 1 }) { throw Error(NO_MEMORY) }
            }
            var logged = emptyList<String>()
            fun log(): String {
                val message = "${logged.size + 1}"
                logged = logged + message
                test.log(message)
                return message
            }
            // How many dispatches an entry takes depends on whether the worker still looks as it comes.
            eventually(timeout = 30.seconds) {
                val hasFailed = dispatches.value > failing
                if (!hasFailed && remote.landed.size == logged.size) {
                    val _ = log()
                }
                hasFailed
            }

            val last = log()

            // Logged while the dispatch is still failing, or woken by the one that fails, it is left to the next call.
            eventually(timeout = 30.seconds) {
                val isWritten = last in remote.landed
                if (!isWritten) {
                    val _ = log()
                }
                isWritten
            }
            assertEquals(FlushEnd.Settled, test.flush(30.seconds))
            assertEquals(logged.size.toLong(), remote.landed.count { it in logged } + test.health.dropped!!)
        }
    }
}
