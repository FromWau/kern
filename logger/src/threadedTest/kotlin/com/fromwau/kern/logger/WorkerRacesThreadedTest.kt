@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.CoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlin.time.measureTime
import kotlin.time.measureTimedValue
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/** What a flush, a close, a mend or a removal does at one certain moment of a worker's round. */
class WorkerRacesThreadedTest {
    private val logger = testLogger()
    private val log = logger.tag("app")
    private val reached = atomic(false)
    private val release = Gate()

    @AfterTest
    fun cleanup() {
        release.open()
        logger.failAt = null
        logger.removeAll()
    }

    private fun hold() {
        reached.value = true
        release.await()
    }

    @Test
    fun `a mend during a write does not cut the backoff after it short`() = runTest {
        val sink = Recorder(
            onFailure = SinkFailure.Retry(1.minutes),
            failWith = { _, _ -> refused },
            onWrite = { hold() },
        )
        val installed = logger.addOrFail(sink)
        log.i { "one" }
        eventually { reached.value }

        logger.mend()
        release.open()

        eventually { installed.health.value.failures >= 1L && installed.isAsleep }
        realDelay(50.milliseconds)
        assertEquals(1, sink.attempts)
    }

    @Test
    fun `a sink added back and removed while an earlier call into it hangs is let go of in time`() = runTest {
        val sink = Recorder(onWrite = { hold() })
        val first = logger.addOrFail(sink)
        log.i { "hangs" }
        eventually { reached.value }
        logger.removeOrFail(sink)
        assertEquals<SinkState>(SinkState.Done.Abandoned, first.state.first { it is SinkState.Done })
        val second = logger.addOrFail(sink)
        log.i { "waits" }

        logger.removeOrFail(sink)

        eventually(2.seconds) { second.state.value == SinkState.Done.Abandoned }
        assertEquals(0, second.queued)
        assertEquals(1, second.health.value.dropped)
        val third = logger.addOrFail(sink)
        log.i { "goes on" }
        release.open()
        eventually { sink.messages.lastOrNull() == "goes on" }
        assertEquals(listOf("hangs", "goes on"), sink.messages.filter { "dropped" !in it })
        assertEquals(0, third.health.value.dropped)
        eventually { logger.abandoned.value.isEmpty() }
        assertEquals(1, sink.closes, "closed by the first handle alone")
    }

    @Test
    fun `a start that fails once another worker runs does not show in health`() = runTest {
        val refuse: () -> CoroutineDispatcher = { error("no thread") }
        logger.workerDispatcher = refuse
        val hasWritten = Gate()
        val sink = Recorder(onWrite = { hasWritten.open() })
        val installed = logger.addOrFail(sink)
        log.i { "one" }
        assertNotNull(installed.health.value.lastError)
        logger.workerDispatcher = {
            // Another call mends in the middle of this one's start, and its worker runs first.
            logger.workerDispatcher = { sinkDispatcher() }
            logger.mend()
            hasWritten.await()
            refuse()
        }

        log.i { "two" }

        eventually { sink.messages == listOf("one", "two") }
        assertEquals(SinkHealth(), installed.health.value)
    }

    @Test
    fun `a removed sink whose watch could not start is let go of once the next call mends it`() = runTest {
        val sink = Recorder(onWrite = { hold() })
        val installed = logger.addOrFail(sink)
        val _ = logger.addOrFail(Recorder("stays"))
        log.i { "hangs" }
        eventually { reached.value }
        logger.workerDispatcher = { error("no thread") }
        logger.removeOrFail(sink)
        assertEquals<SinkState>(SinkState.Draining, installed.state.value)
        logger.workerDispatcher = { sinkDispatcher() }

        log.i { "a call that mends" }

        eventually(2.seconds) { installed.state.value == SinkState.Done.Abandoned }
    }

    @Test
    fun `a removed sink whose watch was ended is let go of once a call mends it`() = runTest {
        val sink = Recorder(onWrite = { hold() })
        val installed = logger.addOrFail(sink)
        val _ = logger.addOrFail(Recorder("stays"))
        log.i { "hangs" }
        eventually { reached.value }
        // The watch starts, and never gets to its own code, as on a full heap.
        logger.workerDispatcher = {
            object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) = context[Job]!!.cancel()
            }
        }
        logger.removeOrFail(sink)
        logger.workerDispatcher = { sinkDispatcher() }
        logger.isMendDue.store(true)

        log.i { "a call that mends" }

        eventually(2.seconds) { installed.state.value == SinkState.Done.Abandoned }
    }

    @Test
    fun `a batch that waits for its retry is counted when its sink is let go of in a close`() = runTest {
        val sink = BatchRecorder(
            onFailure = SinkFailure.Retry(1.minutes),
            failWith = { _, _ -> refused },
            onClose = { hold() },
        )
        val installed = logger.addOrFail(sink)
        val isRetryAwaited = atomic(false)
        installed.beforeCloseCall = {
            log.i { "waits" }
            isRetryAwaited.value = null != runBlockingOrNull {
                eventually { installed.health.value.failures == 1L && installed.isAsleep }
            }
        }
        val closed = async(Dispatchers.Default) { installed.close(300.milliseconds) }
        eventually { reached.value }
        assertTrue(isRetryAwaited.value, "the batch was not waiting for its retry")
        val _ = closed.await()

        logger.removeOrFail(sink)

        assertEquals<SinkState>(SinkState.Done.Abandoned, installed.state.first { it is SinkState.Done })
        assertEquals(0, installed.queued)
        assertEquals(1, installed.health.value.dropped)
        assertEquals(Err(FlushError.Lost(mapOf("batches" to 1L), emptyMap())), logger.awaitFlushed())
        assertEquals(Err(CloseError(mapOf("batches" to listOf(SinkError.Lost(1))))), logger.awaitClosed())
        release.open()
        eventually { installed.callsReturned.isCompleted }
        assertEquals(1, sink.givenUp.count { batch -> batch.map { it.message } == listOf("waits") }, "${sink.givenUp}")
    }

    @Test
    fun `a flush never sees a failed write before health has its error`() = runTest {
        val firstWrite = Gate()
        val secondWrite = Gate()
        val sink = Recorder(
            onFailure = SinkFailure.Retry(1.milliseconds),
            failWith = { _, _ -> refused },
            onWrite = { entry -> if (entry.message == "one") firstWrite.await() },
        )
        val installed = logger.addOrFail(sink)
        val failures = atomic(0)
        logger.failAt = { step ->
            if (step == Logger.Step.FAILED && failures.incrementAndGet() == 1) {
                hold()
                secondWrite.open()
            }
        }
        log.i { "one" }
        eventually { sink.attempts == 1 }
        val waiting = installed.beginWait()
        val before = InstalledSink.Wait(installed, waiting.target, writesBegun = 0, closeDrops = 0)
        firstWrite.open()
        eventually { reached.value }

        val deadline = TimeSource.Monotonic.markNow() + 5.seconds
        val pending = async(Dispatchers.Default) {
            installed.awaitDrained(before, deadline, retryFailureEndsWait = true)
        }
        realDelay(50.milliseconds)
        release.open()

        assertEquals(refused, assertIs<Pending.GaveUp>(pending.await()).error)
    }

    @Test
    fun `a close asked for in the middle of a round sends the pending warning first and closes once`() = runTest {
        val calls = atomic(emptyList<String>())
        val remote = SendRecorder(onSend = { _, entries ->
            calls.value += entries.map { it.message }
            null
        }).sink as SuspendingSink
        val counting = object : SuspendingSink by remote {
            override fun close(): EmptyResult<SinkError> {
                calls.value += "closed"
                return Ok(Unit)
            }
        }
        val installed = logger.addOrFail(counting)
        log.i { "one" }
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        eventually { installed.isAsleep }
        logger.failAt = { if (it == Logger.Step.LOOKED && !reached.value) hold() }
        logger.mend()
        eventually { reached.value }
        installed.lose(3)

        val closed = async(Dispatchers.Default) { installed.close() }
        eventually { installed.isCloseAsked }
        release.open()
        val _ = closed.await()

        val warning = "dropped 3 entries this sink did not take"
        assertEquals(listOf("one", warning, "closed"), calls.value.map { it.substringBefore(", logged") })
    }

    @Test
    fun `a mend reaches a worker that found nothing to do and does not sleep yet`() = runTest {
        val sink = Recorder()
        val installed = logger.addOrFail(sink)
        val takes = atomic(0)
        val reports = atomic(0)
        val replaced = atomic(0)
        val isWakeFailing = atomic(false)
        // A failure the worker could not report is reported again right before it next sleeps, which holds it there.
        logger.failAt = { step ->
            when (step) {
                Logger.Step.TAKEN -> if (takes.incrementAndGet() == 1) error("full")
                Logger.Step.REPORTING -> when (reports.incrementAndGet()) {
                    1 -> error("full")
                    2 -> hold()
                }
                Logger.Step.WAKING -> if (isWakeFailing.value) error("full")
                Logger.Step.REPLACING -> replaced.incrementAndGet()
                else -> Unit
            }
        }
        log.i { "lost" }
        eventually { reached.value }
        val replacedBefore = replaced.value
        isWakeFailing.value = true
        log.i { "one" }
        isWakeFailing.value = false

        logger.mend()
        assertEquals(1, installed.queued)
        release.open()

        // Behind the warning about the lost one.
        eventually { sink.messages.lastOrNull() == "one" }
        assertEquals(replacedBefore, replaced.value)
    }

    @Test
    fun `a sink is closed again after its worker was stopped halfway in a close`() = runTest {
        val workers = atomic(emptySet<CoroutineContext>())
        logger.workerDispatcher = {
            val behind = sinkDispatcher()
            object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    workers.update { it + context }
                    behind.dispatch(context, block)
                }
            }
        }
        val closes = atomic(0)
        val sink = object : LogSink {
            override val name = "closing"

            override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> = Ok(Unit)

            override fun close(): EmptyResult<SinkError> {
                if (closes.incrementAndGet() == 1) {
                    // Only the one this runs in still has its place.
                    workers.value.forEach { context ->
                        context[CoroutineExceptionHandler]!!.handleException(context, Error("stopped for a test"))
                    }
                    // The worker that comes next has none of what a finally of this one would have done.
                    release.await(30.seconds)
                }
                return Ok(Unit)
            }
        }
        val installed = logger.addOrFail(sink)
        log.i { "one" }
        eventually { installed.queued == 0 && installed.isAsleep }

        (val stopped = value, val took = duration) =
            measureTimedValue { withContext(Dispatchers.Default) { logger.awaitClosed(4.seconds) } }

        assertIs<SinkError.Dropped>(assertIs<Err<CloseError>>(stopped).error.errors.getValue("closing").single())
        assertTrue(took < 3.seconds, "the close took $took")
        assertEquals(Ok(Unit), logger.awaitClosed(2.seconds))
        assertEquals(2, closes.value)
    }

    @Test
    fun `a call that waits for room in a queue of one wakes a worker whose wake was lost`() = runTest {
        val sink = Recorder(capacity = 1, drop = DropPolicy.Wait(10.seconds))
        val installed = logger.addOrFail(sink)
        log.i { "before" }
        eventually { sink.messages == listOf("before") && installed.queued == 0 && installed.isAsleep }
        val isDue = atomic(true)
        logger.failAt = {
            if (it == Logger.Step.WAKING && isDue.compareAndSet(expect = true, update = false)) error("full")
        }
        log.i { "unheard" }
        // As where a full heap ended the call before it could say so.
        logger.isMendDue.store(false)

        val took = withContext(Dispatchers.Default) { measureTime { log.i { "waits" } } }

        assertTrue(took < 5.seconds, "the call waited $took")
        eventually { sink.messages == listOf("before", "unheard", "waits") }
    }

    /** Closes [sink] with no time while its worker has taken an entry and stands at [step], before the call. */
    private suspend fun closeAt(step: Logger.Step, sink: LogSink): InstalledSink {
        val installed = logger.addOrFail(sink)
        logger.failAt = { if (it == step) hold() }
        log.i { "taken" }
        log.i { "queued" }
        eventually { reached.value }

        assertEquals(installed.closeFailed(SinkError.TimedOut(2)), installed.close(Duration.ZERO))
        release.open()

        eventually { installed.queued == 0 && !installed.isCloseAsked && installed.isAsleep }
        assertEquals(2, installed.health.value.dropped)
        return installed
    }

    private fun List<LogEntry>.ofTheApp() = filter { it.tag != INTERNAL_TAG }.map { it.message }

    @Test
    fun `a close with no time drops an entry the worker took but has not begun to write`() = runTest {
        val sink = Recorder()

        val _ = closeAt(Logger.Step.WRITING, sink)

        assertEquals(emptyList(), sink.entries.ofTheApp())
        assertEquals(1, sink.closes)
    }

    @Test
    fun `a close with no time drops a batch the worker took but has not begun to write`() = runTest {
        val sink = BatchRecorder()

        val _ = closeAt(Logger.Step.WRITING, sink)

        assertEquals(emptyList(), sink.batches.flatten().ofTheApp())
        assertEquals(emptyList(), sink.givenUp.flatten().ofTheApp())
        assertEquals(1, sink.closes)
    }

    @Test
    fun `a close with no time drops entries whose send has not begun`() = runTest {
        val remote = SendRecorder(gather = Duration.ZERO)

        val _ = closeAt(Logger.Step.RESUMING, remote.sink)

        assertEquals(emptyList(), remote.sent.flatten().ofTheApp())
    }

    @Test
    fun `a removed sink closed with no time writes nothing it had left`() = runTest {
        // Or the removal gives up on the sink before the close can.
        logger.retireTimeout.store(1.minutes)
        // The removal ends the wait after the first call, and nothing but a close that after the second.
        val sink = Recorder(
            onFailure = SinkFailure.Retry(10.minutes),
            failWith = { attempt, _ ->
                if (attempt == 1) hold()
                refused.takeIf { attempt <= 2 }
            },
        )
        val installed = logger.addOrFail(sink)
        repeat(3) { log.i { "line $it" } }
        eventually { reached.value }
        logger.removeOrFail(sink)
        release.open()
        eventually { installed.health.value.failures == 2L && installed.isAsleep }

        assertEquals(installed.closeFailed(SinkError.TimedOut(3)), installed.close(Duration.ZERO))

        eventually { installed.isDone }
        assertEquals<SinkState>(SinkState.Done.Closed, installed.state.value)
        assertEquals(emptyList(), sink.entries.ofTheApp())
        assertEquals(3, installed.health.value.dropped)
    }

    @Test
    fun `a sink that fails is not called healthy by a close that drops what it was to try again`() = runTest {
        val sink = Recorder(
            onFailure = SinkFailure.Retry(10.milliseconds),
            failWith = { attempt, _ -> refused.takeIf { attempt == 1 } },
        )
        val installed = logger.addOrFail(sink)
        logger.failAt = { step -> if (step == Logger.Step.WRITING && sink.attempts == 1) hold() }
        log.i { "one" }
        eventually { reached.value }
        installed.beforeCloseCall = { assertNotNull(installed.health.value.failingSince) }
        val taken = Gate()
        val given = atomic(0)
        installed.afterCloseDropCounted = {
            given.incrementAndGet()
            taken.open()
        }
        assertEquals(installed.closeFailed(SinkError.TimedOut(1)), installed.close(Duration.ZERO))
        release.open()

        taken.await()
        eventually { installed.queued == 0 && installed.isAsleep && !installed.isCloseAsked }
        assertEquals(1, given.value)
        assertEquals(emptyList(), sink.entries.ofTheApp())
        assertEquals(refused, installed.health.value.lastError)
    }

    @Test
    fun `a warning whose call a close with no time stops comes with the next entry`() = runTest {
        val remote = SendRecorder(gather = Duration.ZERO)
        val installed = logger.addOrFail(remote.sink)
        installed.lose(3)
        logger.failAt = { if (it == Logger.Step.RESUMING) hold() }
        log.i { "taken" }
        eventually { reached.value }

        assertEquals(installed.closeFailed(SinkError.TimedOut(1), SinkError.Lost(3)), installed.close(Duration.ZERO))
        release.open()
        eventually { installed.queued == 0 && !installed.isCloseAsked && installed.isAsleep }
        assertEquals(4, installed.pendingGap)
        log.i { "next" }

        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        assertEquals(listOf("next"), remote.sent.flatten().ofTheApp())
    }
}
