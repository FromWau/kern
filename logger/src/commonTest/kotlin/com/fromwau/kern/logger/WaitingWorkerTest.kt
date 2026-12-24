@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

/** Wherever a healthy worker waits, it is left alone: no entry is lost or sent twice, and no failure is reported. */
class WaitingWorkerTest {
    private val reports = mutableListOf<String>()
    private val logger = testLogger(reports)
    private val log = logger.tag("app")

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    /** Logs [count] entries to a sink that runs [wait] in each send, one at a time, and checks each is sent once. */
    private suspend fun assertSendsAll(count: Int = 5, wait: suspend () -> Unit) {
        val sending = atomic(0)
        val remote = SendRecorder(
            onFailure = SinkFailure.Retry(10.milliseconds),
            batch = 1,
            gather = Duration.ZERO,
        ) { _, _ ->
            assertEquals(1, sending.incrementAndGet(), "two sends at once")
            wait()
            sending.decrementAndGet()
            null
        }
        val installed = logger.addOrFail(remote.sink)

        repeat(count) {
            log.i { "$it" }
            realDelay(5.milliseconds)
        }

        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed(20.seconds))
        assertEquals(List(count) { listOf("$it") }, remote.sentMessages)
        assertLeftAlone(installed)
    }

    private fun assertLeftAlone(installed: InstalledSink) {
        assertEquals(0, installed.health.value.dropped)
        assertEquals(emptyList(), reports.filter { "worker failed" in it })
        assertFalse(logger.isMendDue.load())
    }

    @Test
    fun `a send whose child outlives it is left alone`() = runTest {
        assertSendsAll {
            val _ = CoroutineScope(currentCoroutineContext()).launch(Dispatchers.Default) { delay(100.milliseconds) }
            delay(3.milliseconds)
        }
    }

    @Test
    fun `a send whose child on its own dispatcher outlives it is left alone`() = runTest {
        assertSendsAll {
            val _ = CoroutineScope(currentCoroutineContext()).launch { repeat(5) { delay(10.milliseconds) } }
        }
    }

    @Test
    fun `a send that switches its dispatcher is left alone`() = runTest {
        assertSendsAll { withContext(Dispatchers.Default) { delay(30.milliseconds) } }
    }

    @Test
    fun `a send that cannot be cancelled is left alone`() = runTest {
        assertSendsAll { withContext(NonCancellable) { delay(30.milliseconds) } }
    }

    @Test
    fun `a send with a timeout of its own is left alone`() = runTest {
        assertSendsAll { val _ = withTimeoutOrNull(10.milliseconds) { delay(1.minutes) } }
    }

    @Test
    fun `a send that yields is left alone`() = runTest {
        assertSendsAll { repeat(20) { yield() } }
    }

    @Test
    fun `a send with a child that fails by itself is left alone`() = runTest {
        assertSendsAll {
            supervisorScope { val _ = launch { error("of the sink's own") } }
            delay(20.milliseconds)
        }
    }

    @Test
    fun `a send that starts what fails outside of it is left alone`() = runTest {
        assertSendsAll {
            val _ = CoroutineScope(currentCoroutineContext() + Job()).launch { error("on its own") }
            delay(20.milliseconds)
        }

        eventually { reports.any { "on its own" in it } }
    }

    /** Times out the first of 20 sends as it runs [hang], and checks that it is tried again and the rest go once. */
    private suspend fun assertRetriesTimedOut(hang: suspend () -> Unit) {
        val sending = atomic(0)
        val mostAtOnce = atomic(0)
        val remote = SendRecorder(
            onFailure = SinkFailure.Retry(10.milliseconds),
            batch = 1,
            gather = Duration.ZERO,
            timeout = 60.milliseconds,
        ) { call, _ ->
            val now = sending.incrementAndGet()
            mostAtOnce.update { maxOf(it, now) }
            try {
                if (call == 1) hang()
            } finally {
                sending.decrementAndGet()
            }
            null
        }
        val installed = logger.addOrFail(remote.sink)

        repeat(20) { log.i { "$it" } }

        eventually { installed.queued == 0 }
        assertEquals(List(20) { "$it" }, remote.landed)
        assertEquals(listOf("0", "0", "1"), remote.sentMessages.flatten().take(3))
        assertEquals(1, mostAtOnce.value, "sends at once")
        assertEquals(1, installed.health.value.failures)
        assertLeftAlone(installed)
        eventually { reports.any { "of the cancel handler" in it } }
    }

    @Test
    fun `a send whose cancel handler throws is retried as any other`() = runTest {
        assertRetriesTimedOut {
            suspendCancellableCoroutine<Unit> { waiting ->
                waiting.invokeOnCancellation { error("of the cancel handler") }
            }
        }
    }

    @Test
    fun `a send whose cancel handler throws an Error and that then cleans up is retried as any other`() = runTest {
        assertRetriesTimedOut {
            try {
                suspendCancellableCoroutine<Unit> { waiting ->
                    waiting.invokeOnCancellation { throw AssertionError("of the cancel handler") }
                }
            } finally {
                withContext(NonCancellable) { delay(400.milliseconds) }
            }
        }
    }

    @Test
    fun `a send whose completion handler throws is left alone`() = runTest {
        assertSendsAll {
            val _ = currentCoroutineContext().job.invokeOnCompletion { error("of the completion handler") }
            delay(3.milliseconds)
        }

        eventually { reports.any { "of the completion handler" in it } }
    }

    @Test
    fun `a child that outlives its send is ended by the timeout and the entry counts as sent`() = runTest {
        val childEnded = atomic(0)
        val remote = SendRecorder(batch = 1, gather = Duration.ZERO, timeout = 100.milliseconds) { _, _ ->
            val _ = CoroutineScope(currentCoroutineContext()).launch(Dispatchers.Default) {
                try {
                    delay(1.minutes)
                } finally {
                    val _ = childEnded.incrementAndGet()
                }
            }
            null
        }
        val installed = logger.addOrFail(remote.sink)

        log.i { "first" }
        log.i { "second" }

        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed(20.seconds))
        assertEquals(listOf("first", "second"), remote.landed)
        assertEquals(2, childEnded.value)
        assertLeftAlone(installed)
    }

    @Test
    fun `a send that outlives its timeout keeps its entry until it returns`() = runTest {
        val isOpen = CompletableDeferred<Unit>()
        val remote = SendRecorder(batch = 1, gather = Duration.ZERO, timeout = 50.milliseconds) { _, _ ->
            withContext(NonCancellable) { isOpen.await() }
            null
        }
        val installed = logger.addOrFail(remote.sink)
        log.i { "slow" }
        eventually { remote.sent.size == 1 }

        realDelay(300.milliseconds)
        logger.mend()
        val _ = logger.awaitFlushed(20.milliseconds)
        assertEquals(1, installed.queued)
        isOpen.complete(Unit)

        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        assertEquals(listOf("slow"), remote.landed)
        assertLeftAlone(installed)
    }

    @Test
    fun `a gather and a backoff are left alone`() = runTest {
        val remote = SendRecorder(
            onFailure = SinkFailure.Retry(100.milliseconds),
            gather = 100.milliseconds,
        ) { call, _ -> if (call == 1) refused else null }
        val installed = logger.addOrFail(remote.sink)

        log.i { "gathered" }

        eventually { remote.landed == listOf("gathered") && installed.queued == 0 }
        assertEquals(2, remote.sent.size)
        assertLeftAlone(installed)
    }

    @Test
    fun `a wait for the handle before it is left alone`() = runTest {
        val isOpen = CompletableDeferred<Unit>()
        val remote = SendRecorder(batch = 1, gather = Duration.ZERO, timeout = 10.milliseconds) { call, _ ->
            if (call == 1) withContext(NonCancellable) { isOpen.await() }
            null
        }
        val first = logger.addOrFail(remote.sink)
        log.i { "first" }
        eventually { remote.sent.size == 1 }
        logger.removeOrFail(remote.sink)
        eventually { first.state.value is SinkState.Done }
        val second = logger.addOrFail(remote.sink)
        log.i { "second" }

        realDelay(100.milliseconds)
        assertEquals(1, remote.sent.size)
        isOpen.complete(Unit)

        eventually { remote.landed.lastOrNull() == "second" }
        assertLeftAlone(second)
    }

    @Test
    fun `retries without a pause between them are left alone`() = runTest {
        val sink = Recorder(
            onFailure = SinkFailure.Retry(backoff = Duration.ZERO),
            failWith = { attempt, _ -> refused.takeIf { attempt < 50 } },
        )
        val installed = logger.addOrFail(sink)

        log.i { "retried" }

        eventually { sink.messages == listOf("retried") && installed.queued == 0 }
        assertLeftAlone(installed)
    }
}
