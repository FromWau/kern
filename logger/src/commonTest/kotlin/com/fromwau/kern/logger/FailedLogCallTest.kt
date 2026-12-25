@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.CoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlin.time.measureTimedValue
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/** A stack or heap that runs out inside a call costs that call, never the sink. */
class FailedLogCallTest {
    private class RanOut : Error("ran out")

    private val reports = Reports()
    private val logger = testLogger(reports)
    private val log = logger.tag("app")

    @AfterTest
    fun cleanup() {
        logger.failAt = null
        logger.stopWorkerAt = null
        logger.removeAll()
    }

    private fun failOnceAt(step: Logger.Step) {
        val isDue = atomic(true)
        logger.failAt = { if (it == step && isDue.compareAndSet(expect = true, update = false)) throw RanOut() }
    }

    /** Fails one log call at [step] while the sink idles, and checks that it goes on. */
    private suspend fun assertGoesOnAfter(step: Logger.Step) {
        val sink = Recorder()
        val installed = logger.addOrFail(sink)
        log.i { "before" }
        eventually { sink.messages == listOf("before") && installed.queued == 0 && installed.isAsleep }
        failOnceAt(step)

        log.i { "fails" }
        log.i { "after" }

        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        assertEquals(listOf("before", "fails", "after"), sink.messages)
        logger.removeOrFail(sink)
        eventually { installed.state.value == SinkState.Done.Closed }
        assertEquals(1, sink.closes)
    }

    @Test
    fun `a sink goes on after a log call failed once its entry was queued`() = runTest {
        assertGoesOnAfter(Logger.Step.QUEUED)
    }

    @Test
    fun `a sink goes on after a log call failed as it began to wake the worker`() = runTest {
        assertGoesOnAfter(Logger.Step.WAKING)
    }

    @Test
    fun `a sink goes on after a log call failed having woken the worker`() = runTest {
        assertGoesOnAfter(Logger.Step.WOKEN)
    }

    @Test
    fun `a sink goes on and is closed once removed after a log call failed as it left`() = runTest {
        assertGoesOnAfter(Logger.Step.LEAVING)
    }

    @Test
    fun `the next log call alone wakes a worker that a failed one did not`() = runTest {
        listOf(Logger.Step.QUEUED, Logger.Step.WAKING).forEach { step ->
            val sink = Recorder("$step")
            val installed = logger.addOrFail(sink)
            log.i { "before" }
            eventually { installed.queued == 0 && installed.isAsleep }
            failOnceAt(step)
            log.i { "fails" }

            log.i { "after" }

            eventually { sink.messages == listOf("before", "fails", "after") }
            logger.removeOrFail(sink)
        }
    }

    @Test
    fun `a failed log call counts for the sinks that take its level for its tag`() = runTest {
        val byTag = logger.addOrFail(Recorder("by tag"), SinkConfig(LogLevel.ERROR, tags = mapOf("app" to LogLevel.DEBUG)))
        val quiet = logger.addOrFail(Recorder("quiet"), SinkConfig(LogLevel.DEBUG, tags = mapOf("app" to LogLevel.OFF)))
        failOnceAt(Logger.Step.BUILDING)

        log.i { "fails" }

        val lost = Err(FlushError.Lost(mapOf("by tag" to 1L), stillQueued = emptyMap()))
        assertEquals<Any?>(lost, logger.awaitFlushed())
        assertEquals(1, byTag.health.value.dropped)
        assertEquals(0, quiet.health.value.dropped)
    }

    @Test
    fun `a log call that fails before it began to send counts for the sinks that take its level for its tag`() =
        runTest {
            val byTag = SinkConfig(LogLevel.ERROR, tags = mapOf("app" to LogLevel.DEBUG))
            val byOther = SinkConfig(LogLevel.ERROR, tags = mapOf("other" to LogLevel.DEBUG))
            val _ = logger.addOrFail(Recorder("by tag"), byTag)
            val other = logger.addOrFail(Recorder("by another tag"), byOther)
            failOnceAt(Logger.Step.CHECKING)

            log.i { "fails" }

            assertEquals<Any?>(Err(FlushError.Lost(mapOf("by tag" to 1L), emptyMap())), logger.awaitFlushed())
            assertEquals(0, other.health.value.dropped)
        }

    @Test
    fun `a failed log call counts for the sinks of the config in force once its message is built`() = runTest {
        val _ = logger.addOrFail(Recorder("before"))
        failOnceAt(Logger.Step.BUILDING)

        log.i {
            val after = ConfiguredSink(Recorder("after"), allLevels)
            val byOther = SinkConfig(LogLevel.ERROR, tags = mapOf("other" to LogLevel.DEBUG))
            val other = ConfiguredSink(Recorder("by another tag"), byOther)
            val byTag = SinkConfig(LogLevel.ERROR, tags = mapOf("app" to LogLevel.INFO, "app.part" to LogLevel.OFF))
            val named = ConfiguredSink(Recorder("by tag"), byTag)
            logger.configure { LoggerConfig(listOf(after, other, named)) }.assertSuccess()
            "fails"
        }

        val lost = FlushError.Lost(mapOf("after" to 1L, "by tag" to 1L), emptyMap())
        assertEquals<Any?>(Err(lost), logger.awaitFlushed())
    }

    @Test
    fun `a log call that fails once its entry is held counts for no sink and the entry is written`() = runTest {
        val sink = Recorder()
        val installed = logger.addOrFail(sink)
        logger.holdUntilConfigured()
        failOnceAt(Logger.Step.HELD)

        log.i { "held" }

        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        assertEquals(listOf("held"), sink.messages)
        assertEquals(0, installed.health.value.dropped)
    }

    @Test
    fun `a worker that fails between calls into its sink loses what it held and goes on`() = runTest {
        val sink = Recorder()
        val installed = logger.addOrFail(sink)
        failOnceAt(Logger.Step.WRITING)

        log.i { "lost" }
        eventually { installed.health.value.dropped == 1L }
        log.i { "after" }
        val _ = logger.awaitFlushed()

        assertEquals("after", sink.messages.last())
        assertTrue(reports.any { "its worker failed" in it }, "$reports")
        logger.removeOrFail(sink)
        eventually { installed.state.value == SinkState.Done.Closed }
    }

    @Test
    fun `a worker that fails again as it recovers goes on`() = runTest {
        val sink = Recorder()
        val installed = logger.addOrFail(sink)
        val due = atomic(setOf(Logger.Step.WRITING, Logger.Step.RECOVERING))
        logger.failAt = { step ->
            if (step in due.value) {
                due.value -= step
                throw RanOut()
            }
        }

        log.i { "lost" }
        eventually { due.value.isEmpty() }
        log.i { "after" }

        eventually { sink.messages.lastOrNull() == "after" }
        assertEquals(1, installed.health.value.dropped)
    }

    @Test
    fun `a recovery that fails each time is tried again after a pause`() = runTest {
        val _ = logger.addOrFail(Recorder())
        val tries = atomic(0)
        logger.failAt = { step ->
            if (step == Logger.Step.RECOVERING) tries.incrementAndGet()
            if (step == Logger.Step.WRITING || step == Logger.Step.RECOVERING) throw RanOut()
        }
        val start = TimeSource.Monotonic.markNow()

        log.i { "lost" }
        eventually { tries.value >= 1 }
        realDelay(150.milliseconds)

        val most = start.elapsedNow() / 100.milliseconds + 1
        assertTrue(tries.value <= most, "${tries.value} tries, at most $most are due")
    }

    @Test
    fun `a sink whose worker failed between calls is closed however long a log call holds its removal up`() = runTest {
        val logger = testLogger(reports, retireTimeout = 50.milliseconds)
        val sink = Recorder()
        val installed = logger.addOrFail(sink)
        val isDue = atomic(true)
        logger.failAt = {
            if (it == Logger.Step.WRITING && isDue.compareAndSet(expect = true, update = false)) throw RanOut()
        }
        logger.tag("app").i { "lost" }
        eventually { installed.health.value.dropped == 1L }
        val list = Any()
        installed.listOpened(list)

        logger.removeOrFail(sink)
        realDelay(200.milliseconds)
        installed.listEnded(list)

        eventually { installed.state.value is SinkState.Done }
        assertEquals<SinkState>(SinkState.Done.Closed, installed.state.value)
    }

    /**
     * Fails one dispatch, or loses it unseen with [isLosing], and forgets every later one, as a dispatcher does whose
     * own bookkeeping failed halfway.
     */
    private inner class Breaking(private val behind: CoroutineDispatcher) : CoroutineDispatcher() {
        private val isBroken = atomic(false)

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (isBroken.value) return
            if (isBreakDue.compareAndSet(expect = true, update = false)) {
                isBroken.value = true
                if (isLosing.value) return
                throw RanOut()
            }
            running.incrementAndGet()
            behind.dispatch(
                context,
                Runnable {
                    try {
                        block.run()
                    } finally {
                        running.decrementAndGet()
                    }
                },
            )
        }
    }

    // The pieces of a worker or a stall watch dispatched and not over: none once each waits to be dispatched again.
    private val running = atomic(0)

    /** Whether a wake of the worker is a dispatch: one that reaches it between its look and its sleep is none. */
    private val InstalledSink.isSuspended: Boolean
        get() = isAsleep && running.value == 0

    private val isBreakDue = atomic(false)
    private val isLosing = atomic(false)

    /** Breaks the dispatcher of an idle worker with a log call, and checks that [repair] gets its entry written. */
    private suspend fun assertRepairs(repair: suspend (InstalledSink) -> Unit) {
        logger.workerDispatcher = { Breaking(sinkDispatcher()) }
        val sink = Recorder(capacity = 4, drop = DropPolicy.Newest)
        val installed = logger.addOrFail(sink)
        log.i { "before" }
        eventually { sink.messages == listOf("before") && installed.queued == 0 && installed.isSuspended }
        isBreakDue.value = true
        log.i { "unheard" }

        repair(installed)

        eventually { "unheard" in sink.messages }
    }

    @Test
    fun `a log call replaces a worker whose dispatcher broke`() = runTest {
        assertRepairs { log.i { "after" } }
    }

    @Test
    fun `a flush replaces a worker whose dispatcher broke`() = runTest {
        assertRepairs { assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed()) }
    }

    @Test
    fun `a close of the sink alone replaces a worker whose dispatcher broke`() = runTest {
        assertRepairs { assertEquals(Ok(Unit), it.close()) }
    }

    @Test
    fun `a flush replaces a worker whose wake was lost unseen`() = runTest {
        isLosing.value = true
        assertRepairs { assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed()) }
    }

    /** Has a flush fail at [step] as it replaces a worker whose wake was lost, and checks that a log call does it. */
    private suspend fun assertStaysDueAfter(step: Logger.Step) {
        isLosing.value = true
        assertRepairs { installed ->
            failOnceAt(step)
            val _ = installed.beginWait()
            log.i { "after" }
        }
    }

    @Test
    fun `a log call replaces a worker that a flush failed to before it took its place`() = runTest {
        assertStaysDueAfter(Logger.Step.MENDING)
    }

    @Test
    fun `a log call replaces a worker that a flush failed to having taken its place`() = runTest {
        assertStaysDueAfter(Logger.Step.REPLACING)
    }

    /** Has a worker sleep in a long backoff, and checks that no worker is left over once [replace] and a log call ran. */
    private suspend fun assertLeavesOneWorker(replace: (InstalledSink) -> Unit) {
        logger.workerDispatcher = { Breaking(sinkDispatcher()) }
        val isRefusing = atomic(true)
        val sink = Recorder(
            onFailure = SinkFailure.Retry(backoff = 10.minutes),
            failWith = { _, _ -> if (isRefusing.value) refused else null },
        )
        val installed = logger.addOrFail(sink)
        log.i { "retried" }
        eventually { installed.isAsleep && installed.health.value.failures == 1L }
        eventually { logger.openTasks == 1 }
        isRefusing.value = false

        replace(installed)
        log.i { "after" }

        eventually { sink.messages == listOf("retried", "after") }
        // One left asleep would keep a program on Node running until its backoff is over.
        eventually { logger.openTasks == 1 }
    }

    @Test
    fun `a flush that replaces a worker in its backoff ends it`() = runTest {
        assertLeavesOneWorker { val _ = it.beginWait() }
    }

    @Test
    fun `a log call replaces a worker whose successor a flush could not start`() = runTest {
        assertLeavesOneWorker {
            isBreakDue.value = true
            val _ = it.beginWait()
        }
    }

    /** Loses the wake of an idle worker with nothing queued, which a flush then does not wait for. */
    private suspend fun loseWakeOf(sink: Recorder): InstalledSink {
        logger.workerDispatcher = { Breaking(sinkDispatcher()) }
        val installed = logger.addOrFail(sink)
        log.i { "before" }
        eventually { sink.messages == listOf("before") && installed.queued == 0 && installed.isSuspended }
        isLosing.value = true
        isBreakDue.value = true
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        assertFalse(isBreakDue.value, "no wake was lost")
        return installed
    }

    @Test
    fun `a close replaces a worker whose wake was lost with nothing queued`() = runTest {
        val sink = Recorder()
        val _ = loseWakeOf(sink)

        assertEquals(Ok(Unit), logger.awaitClosed(1.seconds))

        assertEquals(1, sink.closes)
    }

    @Test
    fun `a removal replaces a worker whose wake was lost with nothing queued`() = runTest {
        val sink = Recorder()
        val installed = loseWakeOf(sink)

        logger.removeOrFail(sink)

        eventually { installed.state.value == SinkState.Done.Closed }
        assertEquals(1, sink.closes)
    }

    @Test
    fun `log calls that fill the queue replace a worker whose wake was lost unseen`() = runTest {
        isLosing.value = true
        assertRepairs { repeat(5) { log.i { "more" } } }
    }

    @Test
    fun `a log call replaces a worker whose pause after a failure never ends`() = runTest {
        isLosing.value = true
        logger.workerDispatcher = { Breaking(sinkDispatcher()) }
        val sink = Recorder()
        val installed = logger.addOrFail(sink)
        val due = atomic(setOf(Logger.Step.WRITING, Logger.Step.RECOVERING))
        logger.failAt = { step ->
            if (step in due.value) {
                due.value -= step
                // The next dispatch is the one that ends the pause, where the worker's thread does not wait it out.
                if (step == Logger.Step.RECOVERING && !hasThreads) isBreakDue.value = true
                throw RanOut()
            }
        }
        log.i { "lost" }
        eventually { due.value.isEmpty() && !isBreakDue.value }

        log.i { "after" }

        eventually { "after" in sink.messages }
        assertEquals(1, installed.health.value.dropped)
    }

    /** Has the worker's coroutine stop for good with an entry taken. */
    private suspend fun stopWorkerOf(sink: LogSink, at: Logger.Step = Logger.Step.TAKEN): InstalledSink {
        val isDue = atomic(true)
        val hasStopped = atomic(false)
        logger.stopWorkerAt = { step ->
            if (step == at && isDue.compareAndSet(expect = true, update = false)) {
                sayStopped()
                hasStopped.value = true
                awaitCancellation()
            }
        }
        val installed = logger.addOrFail(sink)
        log.i { "lost" }
        eventually { hasStopped.value }
        return installed
    }

    @Test
    fun `a worker whose coroutine stopped halfway is replaced at once`() = runTest {
        val sink = Recorder()

        val installed = stopWorkerOf(sink)

        eventually { installed.health.value.dropped == 1L && installed.isAsleep }
        assertEquals(0, installed.queued)
        log.i { "after" }
        eventually { "after" in sink.messages }
    }

    @Test
    fun `a worker that fails once more while it handles a failure is replaced`() = runTest {
        val sink = Recorder()
        val installed = logger.addOrFail(sink)
        val due = atomic(setOf(Logger.Step.WRITING, Logger.Step.FAILING))
        logger.failAt = { step ->
            if (step in due.value) {
                due.value -= step
                throw RanOut()
            }
        }

        log.i { "lost" }
        eventually { due.value.isEmpty() }
        log.i { "after" }

        eventually { "after" in sink.messages }
        assertEquals(1, installed.health.value.dropped)
    }

    @Test
    fun `a log call replaces a stopped worker that could not be replaced at once`() = runTest {
        val sink = Recorder()
        failOnceAt(Logger.Step.REPLACING)
        val installed = stopWorkerOf(sink)
        eventually { logger.isMendDue.load() }

        log.i { "after" }

        eventually { "after" in sink.messages }
        assertEquals(1, installed.health.value.dropped)
    }

    @Test
    fun `a flush replaces a worker whose coroutine stopped halfway`() = runTest {
        val sink = Recorder()
        val installed = stopWorkerOf(sink)

        assertEquals(Err(FlushError.Lost(mapOf(sink.name to 1L), emptyMap())), logger.awaitFlushed())

        assertEquals(1, installed.health.value.dropped)
    }

    @Test
    fun `a log call replaces a worker whose coroutine stopped as its send returned`() = runTest {
        val sent = atomic(emptyList<String>())
        val sink = SuspendingSink("sending", gather = Duration.ZERO) { entries, _ ->
            sent.value += entries.map { it.message }
            Ok(Unit)
        }
        val installed = stopWorkerOf(sink, at = Logger.Step.SENT)

        log.i { "after" }

        eventually { sent.value == listOf("lost", "after") }
        assertEquals(0, installed.health.value.dropped, "an entry that was sent counts as lost")
    }

    @Test
    fun `a worker that comes back once another took its place touches nothing any more`() = runTest {
        val isOpen = CompletableDeferred<Unit>()
        val hasReturned = atomic(false)
        val remote = SendRecorder(
            onFailure = SinkFailure.Retry(10.milliseconds),
            batch = 1,
            gather = Duration.ZERO,
        ) { call, _ ->
            if (call == 1) {
                sayStopped()
                withContext(NonCancellable) { isOpen.await() }
                hasReturned.value = true
            }
            null
        }
        val installed = logger.addOrFail(remote.sink)
        log.i { "cut off" }
        log.i { "second" }
        eventually { "second" in remote.landed && installed.queued == 0 && installed.isAsleep }

        isOpen.complete(Unit)
        eventually { hasReturned.value }
        log.i { "third" }

        eventually { "third" in remote.landed && installed.queued == 0 }
        val messages = remote.sentMessages.flatten().filter { "dropped 1 entry" !in it }
        assertEquals(listOf("cut off", "second", "third"), messages)
        assertEquals(1, installed.health.value.dropped)
        assertEquals(0, installed.health.value.failures)
        assertEquals(1, reports.count { "after its worker failed" in it })
    }

    @Test
    fun `a worker whose send could not be resumed is replaced`() = runTest {
        logger.workerDispatcher = { Breaking(sinkDispatcher()) }
        val isOpen = CompletableDeferred<Unit>()
        val remote = SendRecorder(batch = 1, gather = Duration.ZERO) { call, _ ->
            if (call == 1) isOpen.await()
            null
        }
        val installed = logger.addOrFail(remote.sink)
        log.i { "cut off" }
        eventually { remote.sent.size == 1 && running.value == 0 }
        failOnceAt(Logger.Step.RESUMING)
        try {
            isOpen.complete(Unit)
        } catch (_: Throwable) {
            // What the resume failed with, wrapped by the coroutine library.
        }

        eventually { installed.health.value.dropped == 1L && installed.isAsleep }
        log.i { "after" }

        eventually { "after" in remote.landed }
        assertFalse("cut off" in remote.landed)
    }

    @Test
    fun `what a send started ends once the worker stopped in it is replaced`() = runTest {
        val started = atomic<Job?>(null)
        val remote = SendRecorder(batch = 1, gather = Duration.ZERO) { call, _ ->
            if (call == 1) {
                started.value = CoroutineScope(currentCoroutineContext()).launch(Dispatchers.Default) {
                    awaitCancellation()
                }
                sayStopped()
                awaitCancellation()
            }
            null
        }
        val _ = logger.addOrFail(remote.sink)

        log.i { "cut off" }

        eventually { started.value?.isCompleted == true }
    }

    @Test
    fun `a warning about dropped entries that cannot be made costs no other entry`() = runTest {
        val sink = Recorder()
        val installed = logger.addOrFail(sink)
        val isFailing = atomic(true)
        logger.failAt = { step ->
            if (isFailing.value && (step == Logger.Step.OFFERING || step == Logger.Step.WARNING)) throw RanOut()
        }
        log.i { "lost" }
        logger.failAt = { if (isFailing.value && it == Logger.Step.WARNING) throw RanOut() }
        log.i { "after" }
        eventually { "after" in sink.messages }
        assertEquals(1, installed.health.value.dropped)

        isFailing.value = false
        log.i { "later" }

        eventually { sink.messages.any { "dropped 1 entry" in it } }
    }

    @Test
    fun `a send that takes its time is not taken for a worker that stopped`() = runTest {
        val isOpen = CompletableDeferred<Unit>()
        val sending = atomic(0)
        val sent = atomic(emptyList<List<String>>())
        val sink = SuspendingSink("slow", batch = 1) { entries, _ ->
            assertEquals(1, sending.incrementAndGet(), "two workers send at once")
            isOpen.await()
            sent.value += listOf(entries.map { it.message })
            sending.decrementAndGet()
            Ok(Unit)
        }
        val _ = logger.addOrFail(sink)
        log.i { "first" }
        eventually { sending.value == 1 }
        realDelay(20.milliseconds)
        assertFalse(logger.isMendDue.load())

        logger.isMendDue.store(true)
        log.i { "second" }
        assertEquals(1, (logger.awaitFlushed(20.milliseconds) as Ok).let { sending.value })
        isOpen.complete(Unit)

        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        assertEquals(listOf(listOf("first"), listOf("second")), sent.value)
    }

    @Test
    fun `a retry without a pause is not taken for a worker that stopped`() = runTest {
        val left = atomic(50)
        val sink = Recorder(
            onFailure = SinkFailure.Retry(backoff = Duration.ZERO),
            failWith = { _, _ -> if (left.getAndDecrement() > 0) refused else null },
        )
        val installed = logger.addOrFail(sink)

        log.i { "retried" }

        eventually { sink.messages == listOf("retried") }
        assertFalse(logger.isMendDue.load())
        assertEquals(0, installed.health.value.dropped)
    }

    @Test
    fun `a flush and the health return though what log calls lost cannot be reported`() = runTest {
        val installed = logger.addOrFail(Recorder())
        logger.failAt = { if (it == Logger.Step.OFFERING || it == Logger.Step.REPORTING) throw RanOut() }

        log.i { "lost" }
        assertEquals(1, installed.health.value.dropped)
        log.i { "lost too" }

        assertEquals(Err(FlushError.Lost(mapOf(installed.name to 2L), emptyMap())), logger.awaitFlushed())
    }

    @Test
    fun `a worker goes on after a failure it could not report`() = runTest {
        val sink = Recorder()
        val installed = logger.addOrFail(sink)
        val isDue = atomic(true)
        logger.failAt = { step ->
            if (step == Logger.Step.WRITING && isDue.compareAndSet(expect = true, update = false)) throw RanOut()
            if (step == Logger.Step.REPORTING) throw RanOut()
        }

        log.i { "lost" }
        eventually { installed.health.value.dropped == 1L }
        log.i { "after" }

        eventually { "after" in sink.messages }
        logger.failAt = null
        log.i { "idle again" }
        eventually { reports.any { "RanOut" in it } }
    }

    @Test
    fun `an entry whose log call failed before it was queued is lost and counted for every sink that takes it`() =
        runTest {
            val steps = listOf(Logger.Step.BUILDING, Logger.Step.OFFERING)
            steps.forEach { step ->
                val logger = testLogger(reports)
                val log = logger.tag("app")
                val sinks = List(2) { Recorder("$step $it") }
                val taking = sinks.map { logger.addOrFail(it) }
                val quiet = logger.addOrFail(Recorder("$step quiet"), SinkConfig(level = LogLevel.ERROR))
                logger.failAt = { if (it == step) throw RanOut() }

                log.i { "fails" }

                logger.failAt = null
                log.i { "after" }
                val lost = taking.associate { it.name to listOf(SinkError.Lost(1)) }
                assertEquals(Err(FlushError.Lost(taking.associate { it.name to 1L }, emptyMap())), logger.awaitFlushed())
                assertEquals(Err(CloseError(lost)), logger.awaitClosed())
                taking.forEach { assertEquals(1, it.health.value.dropped, it.name) }
                sinks.forEach { assertTrue("after" in it.messages, "${it.messages}") }
                assertEquals(0, quiet.health.value.dropped)
                eventually { reports.any { "$step 0" in it && "RanOut" in it } }
                logger.removeAll()
            }
        }

    @Test
    fun `log calls that failed without room for a call are each counted once`() = runTest {
        val installed = logger.addOrFail(Recorder())
        repeat(3) { installed.addWithoutRoom() }
        assertEquals(3, installed.health.value.dropped)
        assertEquals(3, installed.health.value.dropped)

        installed.addWithoutRoom()
        assertEquals(4, installed.health.value.dropped)
    }

    @Test
    fun `a sink that an entry could not be offered to keeps it from no other sink`() = runTest {
        val failing = logger.addOrFail(Recorder("failing"))
        val other = Recorder("other")
        val _ = logger.addOrFail(other)
        failOnceAt(Logger.Step.OFFERING)

        log.i { "entry" }

        eventually { other.messages == listOf("entry") }
        assertEquals(1, failing.health.value.dropped)
    }

    @Test
    fun `lines are still retried after a close that failed as it gave up on the queue`() = runTest {
        val tried = atomic(emptySet<String>())
        val sink = Recorder(
            onFailure = SinkFailure.Retry(10.milliseconds),
            failWith = { _, entry ->
                val isFirst = entry.message !in tried.value
                tried.value += entry.message
                refused.takeIf { isFirst || entry.message == "given up" }
            },
        )
        val installed = logger.addOrFail(sink)
        log.i { "given up" }
        eventually { installed.health.value.failures > 0 }
        installed.afterAbandonWake = { throw RanOut() }
        val _ = logger.awaitClosed(50.milliseconds)
        installed.afterAbandonWake = {}
        val later = List(3) { "later $it" }

        later.forEach { log.i { it } }

        eventually { sink.messages.filter { it in later } == later }
        assertEquals(1, installed.health.value.dropped)
    }

    @Test
    fun `a line that waits for its retry is written after a close that could not count it as dropped`() = runTest {
        val isRefusing = atomic(true)
        val sink = Recorder(
            onFailure = SinkFailure.Retry(1.minutes),
            failWith = { _, _ -> refused.takeIf { isRefusing.value } },
        )
        val installed = logger.addOrFail(sink)
        log.i { "kept" }
        eventually { installed.health.value.failures > 0 && installed.isAsleep }
        logger.failAt = { step ->
            if (step == Logger.Step.COUNTING && isRefusing.compareAndSet(expect = true, update = false)) throw RanOut()
        }

        // Without time it gives up before it wakes the worker, so no write of the line is under way then.
        val _ = logger.awaitClosed(Duration.ZERO)

        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        assertEquals(listOf("kept"), sink.messages)
        assertEquals(0, installed.health.value.dropped)
    }

    @Test
    fun `a close that breaks off is answered at once and the next one closes the sink`() = runTest {
        assertAnswersBrokenClose(Logger.Step.FAILED)
    }

    @Test
    fun `a close that breaks off is answered though its first answer fails too`() = runTest {
        assertAnswersBrokenClose(Logger.Step.FAILED, Logger.Step.ANSWERING)
    }

    /** Fails once at each of [steps], the first of which is in the worker's close once the sink's own has failed. */
    private suspend fun assertAnswersBrokenClose(vararg steps: Logger.Step) {
        val closes = atomic(0)
        val sink = object : LogSink {
            override val name = "closing"

            override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> = Ok(Unit)

            override fun close(): EmptyResult<SinkError> = if (closes.incrementAndGet() == 1) Err(refused) else Ok(Unit)
        }
        val _ = logger.addOrFail(sink)
        val due = atomic(steps.toSet())
        logger.failAt = { step ->
            if (step in due.value) {
                due.value -= step
                throw RanOut()
            }
        }

        (val closed = value, val took = duration) =
            TimeSource.Monotonic.measureTimedValue { logger.awaitClosed(5.seconds) }

        val error = assertIs<Err<CloseError>>(closed).error.errors.getValue("closing").single()
        assertIs<RanOut>(assertIs<Thrown>(assertIs<SinkError.Dropped>(error).error).throwable)
        assertTrue(took < 3.seconds, "the close took $took")
        assertEquals(emptySet(), due.value)
        assertEquals(Ok(Unit), logger.awaitClosed())
        assertEquals(2, closes.value)
    }
}
