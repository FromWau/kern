package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.becomesTrue
import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A send that the coroutine library loses before the sink's code runs, as it can on a full heap. */
class LostSendTest {
    /** Counts down to the scope that the library fails to make. */
    private class ScopeFailure {
        private val left = atomic(0)

        /** Fails the scope number [count] from now on. */
        fun failAt(count: Int) {
            left.value = count
        }

        fun countScope() {
            if (left.value > 0 && left.decrementAndGet() == 0) throw Error(NO_MEMORY)
        }
    }

    /**
     * [behind] for a library that runs out of memory as [failure] says: a scope adds itself to its context right after
     * it became a child of the scope around it, which then waits for it for ever.
     */
    private class FailingContext(
        private val behind: CoroutineContext,
        private val failure: ScopeFailure,
    ) : CoroutineContext by behind {
        override fun plus(context: CoroutineContext): CoroutineContext {
            if (context is Job) failure.countScope()
            return FailingContext(behind + context, failure)
        }
    }

    /** Runs the first piece of a send only after [late]. */
    private class LateDispatcher(private val late: Duration) : CoroutineDispatcher() {
        private val behind = sinkDispatcher()
        private val isLate = atomic(true)

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            val isSend = context[ContinuationInterceptor] is InsideSink
            if (!isSend || !isLate.compareAndSet(expect = true, update = false)) return behind.dispatch(context, block)
            val _ = CoroutineScope(Job()).launch {
                realDelay(late)
                behind.dispatch(context, block)
            }
        }
    }

    private val failure = ScopeFailure()

    // Of the sends that begin, counted as their time is read, which the scope around each send is made with.
    private val lost = atomic(emptySet<Int>())
    private val begun = atomic(0)

    private fun failing(context: CoroutineContext): CoroutineContext = FailingContext(context, failure)

    /** [recorder]'s sink, whose sends with the numbers in [lost] are lost. */
    private fun losing(recorder: SendRecorder, vararg numbers: Int): LogSink {
        lost.value = numbers.toSet()
        val sink = recorder.sink as SuspendingSink
        return object : SuspendingSink by sink {
            private var reads = 0

            override val timeout: Duration
                get() {
                    // Read once for the error of a send that takes too long, and once for the send.
                    if (++reads % 2 == 0 && begun.incrementAndGet() in lost.value) failure.failAt(count = 2)
                    return sink.timeout
                }
        }
    }

    @Test
    fun `a scope the library fails to make holds the one around it for ever`() = runTest {
        var thrown: Throwable? = null
        val job = CoroutineScope(failing(Job())).launch(sinkDispatcher()) {
            failure.failAt(count = 2)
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
        val test = RunnerUnderTest(losing(remote, 1), context = ::failing)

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
        val test = RunnerUnderTest(losing(remote, 1, 3), context = ::failing)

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
        val test = RunnerUnderTest(losing(remote, 1), context = ::failing)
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
    fun `a sink whose warning before a close was lost is warned again and closed`() = runTest {
        val remote = SendRecorder(gather = Duration.ZERO)
        val test = RunnerUnderTest(losing(remote, 1), context = ::failing)
        test.runner.lostBySink(3, testTime, testTime)

        assertEquals(Ok(Unit), test.close())

        assertEquals(listOf(listOf("warning of 3")), remote.sent.map { it.shown })
        assertEquals(1, remote.closes)
    }

    @Test
    fun `entries that gather go out without a further call where the wait for more is lost`() = runTest {
        val remote = SendRecorder(gather = 20.milliseconds)
        val test = RunnerUnderTest(remote.sink, context = ::failing)
        // The first is the worker itself.
        failure.failAt(count = 2)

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
            failure.failAt(count = 1)
            refused
        }
        val test = RunnerUnderTest(remote.sink, context = ::failing)

        test.log("1")

        eventually { remote.landed == listOf("1") }
        assertEquals(2, remote.sent.size)
        assertEquals(1, test.health.failures)
    }

    @Test
    fun `a send whose time ends before it begins leaves the worker its place`() = runTest {
        val timeout = 20.milliseconds
        val made = atomic(0)
        val isReached = CompletableDeferred<Unit>()
        val goOn = CompletableDeferred<Unit>()
        val remote = SendRecorder(
            onFailure = SinkFailure.Retry(1.milliseconds),
            gather = Duration.ZERO,
            timeout = timeout,
        ) { _, _ ->
            val _ = isReached.complete(Unit)
            withContext(NonCancellable) { goOn.await() }
            null
        }
        val test = RunnerUnderTest(
            remote.sink,
            dispatchers = {
                val _ = made.incrementAndGet()
                LateDispatcher(late = timeout * 5)
            },
        )

        test.log("1")
        isReached.await()
        // Would have another worker take over if the one that sends were taken for lost.
        test.log("2")

        assertFalse(becomesTrue(timeout = moment) { remote.sent.size > 1 }, "two sends at once")
        assertEquals(SinkError.Dropped(SendTimedOut(timeout)), test.health.lastError)
        val _ = goOn.complete(Unit)
        eventually { remote.landed == listOf("1", "2") }
        assertEquals(listOf(listOf("1"), listOf("2")), remote.sentMessages)
        assertEquals(1, made.value)
        assertEquals(1, test.health.failures)
    }

    private companion object {
        const val NO_MEMORY = "for a test"
    }
}
