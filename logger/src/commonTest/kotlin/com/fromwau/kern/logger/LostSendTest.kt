package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.test.support.becomesTrue
import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A send that the coroutine library loses before the sink's code runs, as it can on a full heap. */
class LostSendTest {
    private val failures = ScopeFailures()

    @Test
    fun `a scope the library fails to make holds the one around it for ever`() = runTest {
        var thrown: Throwable? = null
        val job = CoroutineScope(failures.failing(Job())).launch(sinkDispatcher()) {
            failures.failAt(count = 2)
            val _ = withTimeoutOrNull(20.milliseconds) {
                try {
                    withContext(sinkDispatcher()) {}
                } catch (e: Throwable) {
                    thrown = e
                    throw e
                }
            }
        }

        assertFalse(becomesTrue(timeout = 200.milliseconds) { job.isCompleted })
        assertEquals(NO_MEMORY, thrown?.message)
        job.cancel()
        assertFalse(becomesTrue(timeout = 200.milliseconds) { job.isCompleted })
    }

    @Test
    fun `a sink goes on after a lost send whose batch counts as failed`() = runTest {
        val remote = SendRecorder(batch = 2, gather = Duration.ZERO)
        val test = RunnerUnderTest(failures.losing(remote, 1), context = failures::failing)

        test.log("1")
        eventually { test.health.failures == 1L }
        test.log("2", "3", "4")

        assertEquals(FlushEnd.Settled, test.flush())
        assertEquals(listOf("2", "3", "4"), remote.sent.flatten().logged.map { it.message })
        assertEquals(1, test.health.failures)
        assertEquals(mapOf(DropCause.FAILED to 1L), test.health.droppedBy)
        val error = assertIs<Thrown>(assertIs<SinkError.Dropped>(test.health.lastError).error)
        assertEquals(NO_MEMORY, error.throwable.message)
        assertEquals(listOf("threw: $NO_MEMORY"), test.host.events)
        assertEquals(Ok(Unit), test.close())
        assertEquals(1, remote.closes)
    }

    @Test
    fun `a lost batch is written again without a further call where failures are retried`() = runTest {
        val remote = SendRecorder(onFailure = SinkFailure.Retry(10.milliseconds), batch = 2, gather = Duration.ZERO)
        val test = RunnerUnderTest(failures.losing(remote, 1, 3), context = failures::failing)

        test.log("1", "2", "3", "4", "5")

        eventually { remote.landed.size == 5 }
        assertEquals(listOf("1", "2", "3", "4", "5"), remote.sent.flatten().map { it.message })
        assertEquals(2, test.health.failures)
        assertEquals(0, test.health.dropped)
        assertEquals(Ok(Unit), test.close())
    }

    @Test
    fun `the end of its time and the removal of the sink wake nothing of a lost send`() = runTest {
        val sending = atomic(0)
        val mostAtOnce = atomic(0)
        val timeout = 200.milliseconds
        val remote = SendRecorder(
            onFailure = SinkFailure.Retry(1.milliseconds),
            batch = 1,
            gather = Duration.ZERO,
            timeout = timeout,
        ) { _, _ ->
            val now = sending.incrementAndGet()
            if (now > mostAtOnce.value) mostAtOnce.value = now
            realDelay(10.milliseconds)
            sending.decrementAndGet()
            null
        }
        val test = RunnerUnderTest(
            // One that a busy machine holds up for longer would rightly be sent again.
            failures.losing(remote, 1, laterTimeout = 1.minutes),
            context = failures::failing,
        )
        val messages = List(30) { "$it" }

        // Their sends go on while the time of the lost one ends.
        test.log(*messages.toTypedArray())
        eventually(timeout = 20.seconds) { remote.landed.size == messages.size }
        test.remove()
        eventually { test.runner.isDead }
        realDelay(timeout * 2)

        assertEquals(messages, remote.sent.flatten().map { it.message })
        assertEquals(1, mostAtOnce.value)
        assertEquals(1, remote.closes)
        assertEquals(1, test.health.failures)
        assertEquals(0, test.health.dropped)
        assertEquals(SinkState.Done.Closed, test.runner.state.value)
        assertTrue(test.runner.isOver)
        assertEquals(emptyList(), test.failures)
    }

    @Test
    fun `a sink whose warning before a close is lost is closed without it and tells of the entries later`() = runTest {
        val remote = SendRecorder(onFailure = SinkFailure.Retry(1.milliseconds), gather = Duration.ZERO)
        val test = RunnerUnderTest(failures.losing(remote, 1, 2), context = failures::failing)
        test.runner.lostBySink(3, testTime, testTime)

        val error = assertIs<SinkError.Dropped>(test.close().errorOrNull()).error

        assertEquals(NO_MEMORY, assertIs<Thrown>(error).throwable.message)
        assertEquals(1, remote.closes)
        assertEquals(emptyList(), remote.sent)
        assertEquals(mapOf(DropCause.OTHER to 3L), test.health.droppedBy)
        test.log("1")
        eventually { "1" in remote.landed }
        assertEquals(listOf("warning of 3", "1"), remote.sent.flatten().shown)
    }

    @Test
    fun `a removed sink whose warning before its close is lost is closed`() = runTest {
        val remote = SendRecorder(gather = Duration.ZERO)
        val test = RunnerUnderTest(failures.losing(remote, 1, 2), context = failures::failing)
        test.runner.lostBySink(3, testTime, testTime)

        test.remove()

        eventually { test.runner.isDead }
        assertEquals(1, remote.closes)
        assertEquals(SinkState.Done.Closed, test.runner.state.value)
        assertEquals(mapOf(DropCause.OTHER to 3L), test.health.droppedBy)
    }

    @Test
    fun `several sends lost in a row cost no entry and each counts as a failure`() = runTest {
        val remote = SendRecorder(onFailure = SinkFailure.Retry(1.milliseconds), batch = 1, gather = Duration.ZERO)
        val test = RunnerUnderTest(failures.losing(remote, 1, 2, 3, 5, 6), context = failures::failing)

        test.log("1", "2", "3")

        eventually { remote.landed.size == 3 }
        assertEquals(listOf("1", "2", "3"), remote.sent.flatten().map { it.message })
        assertEquals(5, test.health.failures)
        assertEquals(0, test.health.dropped)
    }

    @Test
    fun `a close whose send is lost writes the batch again and closes the sink`() = runTest {
        val remote = SendRecorder(onFailure = SinkFailure.Retry(1.milliseconds))
        val test = RunnerUnderTest(failures.losing(remote, 1), context = failures::failing)
        test.log("1", "2")

        assertEquals(Ok(Unit), test.close())

        assertEquals(listOf(listOf("1", "2")), remote.sentMessages)
        assertEquals(1, remote.closes)
        assertEquals(1, test.health.failures)
    }

    @Test
    fun `a removed sink may be added again though the time of an earlier send could not be had`() = runTest {
        val goOn = CompletableDeferred<Unit>()
        val remote = SendRecorder(batch = 1, gather = Duration.ZERO) { _, _ ->
            withContext(NonCancellable) { goOn.await() }
            null
        }
        val test = RunnerUnderTest(failures.losing(remote, 1, scope = 1), context = failures::failing)
        test.log("1")
        eventually { test.health.failures == 1L }
        test.log("2")
        eventually { remote.sent.size == 1 }

        test.remove(moment)
        eventually { test.runner.isDead }
        assertFalse(test.runner.isOver)
        val _ = goOn.complete(Unit)

        eventually { test.runner.isOver }
        assertEquals(1, remote.closes)
    }

    @Test
    fun `entries that gather go out without a further call where the wait for more is lost`() = runTest {
        val remote = SendRecorder(gather = 20.milliseconds)
        val test = RunnerUnderTest(remote.sink, context = failures::failing)
        failures.failAt(count = 1)

        test.log("1")

        eventually { remote.landed == listOf("1") }
        assertEquals(1, remote.sent.size)
        assertEquals(0, test.health.failures)
    }

    @Test
    fun `a failed batch is written again without a further call where the pause before is lost`() = runTest {
        val remote = SendRecorder(
            onFailure = SinkFailure.Retry(20.milliseconds),
            gather = Duration.ZERO,
        ) { call, _ ->
            if (call > 1) return@SendRecorder null
            failures.failAt(count = 1)
            refused
        }
        val test = RunnerUnderTest(remote.sink, context = failures::failing)

        test.log("1")

        eventually { remote.landed == listOf("1") }
        assertEquals(2, remote.sent.size)
        assertEquals(1, test.health.failures)
    }

    @Test
    fun `a sink goes on after a send that the library cancelled and never ends`() = runTest {
        val isCancelled = atomic(false)
        val remote = SendRecorder(batch = 1, gather = Duration.ZERO) { call, _ ->
            if (call == 1) {
                generateSequence(currentCoroutineContext()[Job]) { it.parent }.last().cancel()
                isCancelled.value = true
                withContext(NonCancellable) { awaitCancellation() }
            }
            null
        }
        val test = RunnerUnderTest(remote.sink)
        test.log("1")
        eventually { isCancelled.value }

        test.log("2")

        eventually { "2" in remote.landed }
        assertEquals(mapOf(DropCause.FAILED to 1L), test.health.droppedBy)
    }
}
