@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.test.support.eventually
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.atomicfu.AtomicBoolean
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What a collector or a configure lambda of the app's does never holds up the logger. */
class ForeignCodeThreadedTest {
    // Not removed from after a test, as that would wait for a lock a failing test left taken.
    private val reports = Reports()
    private val logger = testLogger(reports)
    private val log = logger.tag("app")
    private val app = CoroutineScope(Dispatchers.Default)
    private val release = Gate()
    private val timeout = 200.milliseconds

    @AfterTest
    fun cleanup() {
        release.open()
        app.cancel()
    }

    /**
     * Runs [call] on a thread of its own, which a failing test leaves behind blocked, and checks that it ended by
     * itself, well before anything the app holds up in these tests lets go.
     */
    private suspend fun <T : Any> inTime(call: suspend () -> T): T = withContext(Dispatchers.Default) {
        val running = app.async { call() }
        withTimeoutOrNull(10.seconds) { running.await() } ?: fail("the call did not return")
    }

    /** Runs [then] in place on the first value [flow] takes from now on. */
    private fun <T> onNext(flow: StateFlow<T>, then: suspend () -> Unit) {
        val _ = app.launch(Dispatchers.Unconfined) {
            val _ = flow.drop(1).first()
            then()
        }
    }

    private suspend fun addHanging(entries: Int): InstalledSink {
        val sink = Recorder("hangs", onWrite = { release.await(20.seconds) })
        val installed = logger.addOrFail(sink)
        repeat(entries) { log.i { "entry $it" } }
        eventually { sink.attempts == 1 }
        return installed
    }

    @Test
    fun `a close ends while a health collector flushes the logger`() = runTest {
        val installed = addHanging(entries = 5)
        val flushed = CompletableDeferred<Unit>()
        onNext(installed.health) {
            val _ = logger.flush(timeout)
            flushed.complete(Unit)
        }

        assertEquals(installed.closeFailed(SinkError.TimedOut(5)), inTime { logger.close(timeout) })

        inTime { flushed.await() }
        val _ = inTime { logger.flush(timeout) }
    }

    @Test
    fun `a close ends while a health collector waits for the thread that closes`() = runTest {
        val installed = addHanging(entries = 5)
        val closed = Gate()
        onNext(installed.health) { closed.await(20.seconds) }

        val result = inTime { logger.close(timeout).also { closed.open() } }

        assertEquals(installed.closeFailed(SinkError.TimedOut(5)), result)
    }

    @Test
    fun `no collector of any flow holds up the logger`() = runTest {
        // Drains until its collector ran: a sink that came and went before that would never show in draining.
        val seenDraining = Gate()
        logger.retireTimeout.store(20.seconds)
        val sink = Recorder("removed", onWrite = { seenDraining.await(20.seconds) })
        val installed = logger.addOrFail(sink)
        log.i { "drains" }
        val collected = atomic(0)
        val flows = listOf(
            logger.config,
            logger.sinks,
            logger.draining,
            logger.heldDropped,
            installed.state,
            installed.config,
        )
        flows.forEach { flow ->
            onNext(flow) {
                val _ = collected.incrementAndGet()
                if (flow === logger.draining) seenDraining.open()
                release.await(20.seconds)
            }
        }
        val other = Recorder("other")

        inTime {
            logger.holdUntilConfigured()
            repeat(1025) { log.i { "held" } }
            val _ = logger.configure { config ->
                config.copy(sinks = config.sinks.map { it.copy(config = SinkConfig(level = LogLevel.WARN)) })
            }
            logger.removeOrFail(sink)
            val _ = logger.addOrFail(other)
        }

        eventually { collected.value == flows.size }
        eventually { installed.state.value == SinkState.Done.Closed }
        assertEquals(Ok(Unit), inTime { logger.close(5.seconds) })
        assertEquals(1, other.closes)
    }

    @Test
    fun `a value a flush or close left is read at once while a collector blocks`() = runTest {
        val installed = addHanging(entries = 5)
        onNext(installed.health) { release.await(20.seconds) }

        val _ = inTime { logger.close(timeout) }
        assertEquals(4, installed.health.value.dropped)

        repeat(2) { log.i { "later" } }
        val _ = inTime { logger.close(timeout) }
        assertEquals(6, installed.health.value.dropped)
        assertEquals(6, inTime { installed.health.first() }.dropped)
    }

    @Test
    fun `a close and a flush end while a configure lambda does not return`() = runTest {
        val old = Recorder("old")
        val _ = logger.addOrFail(old)
        val added = Recorder("added")
        val configuring = CompletableDeferred<Unit>()
        val configured = app.async {
            logger.configure { config ->
                configuring.complete(Unit)
                release.await(20.seconds)
                config.copy(sinks = config.sinks + ConfiguredSink(added, allLevels))
            }
        }
        configuring.await()
        log.i { "before" }

        assertEquals(Ok(Flushed.FullyWritten), inTime { logger.flush() })
        assertEquals(Ok(Unit), inTime { logger.close() })
        assertEquals(listOf("before"), old.messages)
        assertEquals(1, old.closes)

        // The change then applies as if made after the close, which has not closed its new sink.
        release.open()
        assertEquals(Ok(Unit), configured.await())
        assertEquals(0, added.closes)
        log.i { "after" }
        assertEquals(Ok(Unit), inTime { logger.close() })
        assertEquals(listOf("after"), added.messages)
    }

    @Test
    fun `a close ends while configure reads a property of a new sink that does not return`() = runTest {
        val reading = CompletableDeferred<Unit>()
        val slow = object : LogSink by Recorder("slow") {
            override val capacity: Int
                get() {
                    reading.complete(Unit)
                    release.await(20.seconds)
                    return 10
                }
        }
        val _ = app.launch { val _ = logger.addOrFail(slow) }
        reading.await()

        assertEquals(Ok(Unit), inTime { logger.close() })
    }

    @Test
    fun `two configures at once both apply and run their lambda once`() = runTest {
        val runs = atomic(0)
        withContext(Dispatchers.Default) {
            repeat(20) { round ->
                launch {
                    val _ = logger.configure { config ->
                        val _ = runs.incrementAndGet()
                        config.copy(sinks = config.sinks + ConfiguredSink(Recorder("sink $round"), allLevels))
                    }
                }
            }
        }

        assertEquals(20, runs.value)
        assertEquals(List(20) { "sink $it" }.toSet(), logger.sinks.value.map { it.name }.toSet())
    }

    /** Adds a sink named "r" that loses [entries] entries, removes it and waits until the logger let go of it. */
    private suspend fun loseAndRemove(entries: Int) {
        val sink = Recorder("r", failWith = { _, _ -> refused })
        val installed = logger.addOrFail(sink)
        repeat(entries) { sink.logTo(logger) }
        eventually { installed.health.value.dropped == entries.toLong() }
        logger.removeOrFail(sink)
        eventually { installed.isDone && logger.draining.value.isEmpty() }
    }

    private fun Recorder.logTo(logger: Logger) = logger.tag(name).i { "lost" }

    @Test
    fun `two closes at once take a loss from the next flush once`() = runTest {
        val gated = Recorder("gated")
        val installed = logger.addOrFail(gated)
        loseAndRemove(entries = 3)
        val waiting = atomic(0)
        installed.beforeCloseCall = {
            val _ = waiting.incrementAndGet()
            release.await(20.seconds)
        }
        val closes = List(2) { app.async { logger.awaitClosed(20.seconds) } }
        eventually { waiting.value == 2 }
        loseAndRemove(entries = 5)

        release.open()
        closes.forEach { val _ = it.await() }

        assertEquals(Err(FlushError.Lost(mapOf("r" to 5L), emptyMap())), logger.awaitFlushed())
    }

    @Test
    fun `what a cancelled awaitClosed dropped is reported by the next flush`() = runTest {
        val installed = addHanging(entries = 5)
        val closing = app.launch { val _ = logger.awaitClosed(2.seconds) }
        eventually { installed.isWaitedFor }
        closing.cancelAndJoin()
        eventually { installed.health.value.dropped == 4L }
        release.open()

        assertEquals(Err(FlushError.Lost(mapOf("hangs" to 4L), emptyMap())), logger.awaitFlushed())
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
    }

    @Test
    fun `a write that fails after a close reported it as pending is not reported by the next flush`() = runTest {
        val sink = Recorder(
            "late",
            onFailure = SinkFailure.Retry(backoff = 10.seconds),
            onWrite = { release.await(20.seconds) },
            failWith = { attempt, _ -> if (attempt == 1) refused else null },
        )
        val installed = logger.addOrFail(sink)
        repeat(3) { log.i { "entry $it" } }
        eventually { sink.attempts == 1 }
        assertEquals(installed.closeFailed(SinkError.TimedOut(3)), inTime { logger.close(timeout) })

        release.open()

        eventually { installed.health.value.dropped == 3L }
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        assertEquals(listOf<SinkError>(SinkError.Lost(3)), logger.awaitClosed().errorOrNull()?.errors?.get("late"))
    }

    @Test
    fun `a sink whose close closes the logger from another thread is not closed again and again`() = runTest {
        val sink = BatchRecorder(
            "loops",
            onClose = {
                val _ = runBlockingOrNull { app.async { logger.close(20.milliseconds) }.await() }
            },
        )
        val _ = logger.addOrFail(sink)

        val _ = inTime { logger.close(5.seconds) }

        withContext(Dispatchers.Default) { delay(1.seconds) }
        assertEquals(1, sink.closes)
    }

    /** Adds a sink with two entries that it fails to write while [isFailing]. */
    private suspend fun addFailing(isFailing: AtomicBoolean): Pair<InstalledSink, Recorder> {
        val sink = Recorder(
            "held",
            onFailure = SinkFailure.Retry(backoff = 10.milliseconds),
            failWith = { _, _ -> if (isFailing.value) refused else null },
        )
        val installed = logger.addOrFail(sink)
        repeat(2) { log.i { "entry $it" } }
        eventually { installed.health.value.failures > 0 }
        return installed to sink
    }

    @Test
    fun `a close cut off after it dropped what was queued reports it as pending once`() = runTest {
        val isFailing = atomic(true)
        (val installed = first) = addFailing(isFailing)
        val held = Gate()
        installed.beforeCloseCall = {
            held.open()
            release.await(20.seconds)
        }
        val wait = installed.beginWait()
        val noTime = WaitLimit(Duration.ZERO, idle = Duration.ZERO)
        val closing = installed.startClosing(wait, noTime, once = false, callers = emptyList())
        eventually { held.isOpen }
        eventually { installed.health.value.dropped == 2L }

        val cutOff = logger.closeResultOf(listOf(installed.cutOff(wait)))

        assertEquals(installed.closeFailed(SinkError.TimedOut(2)), cutOff)
        isFailing.value = false
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        release.open()
        val _ = closing.await()
        assertEquals(installed.closeFailed(SinkError.Lost(2)), logger.awaitClosed())
    }

    @Test
    fun `a close that gives up just as the worker took an entry drops that entry once its write fails`() = runTest {
        val sink = Recorder("held", onFailure = SinkFailure.Retry(1.hours), failWith = { _, _ -> refused })
        val installed = logger.addOrFail(sink)
        val taken = Gate()
        logger.failAt = { step ->
            if (step == Logger.Step.TAKEN) {
                taken.open()
                release.await(20.seconds)
            }
        }
        log.i { "taken" }
        taken.await(20.seconds)
        val gaveUp = Gate()
        installed.beforeCloseCall = { gaveUp.open() }
        val closing = app.async { installed.close(Duration.ZERO) }
        gaveUp.await(20.seconds)

        release.open()
        val _ = closing.await()

        eventually { installed.queued == 0 }
        assertEquals(1, installed.health.value.dropped)
    }

    @Test
    fun `a close cut off before it gave up drops nothing after it returned`() = runTest {
        val isFailing = atomic(true)
        (val installed = first, val sink = second) = addFailing(isFailing)
        val held = Gate()
        installed.beforeGivingUp = {
            held.open()
            release.await(20.seconds)
        }
        assertEquals(installed.closeFailed(SinkError.TimedOut(2)), inTime { logger.close(timeout) })
        assertTrue(held.isOpen, "the close was not held")
        isFailing.value = false

        log.i { "after the close" }
        release.open()

        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        assertEquals(listOf("entry 0", "entry 1", "after the close"), sink.messages)
        assertEquals(0, installed.health.value.dropped)
        assertEquals(Ok(Unit), logger.awaitClosed())
    }

    @Test
    fun `a sink whose close closes the logger does not wait for the sink from inside whose close it is closed`() =
        runTest {
            val fromFirst = atomic<EmptyResult<CloseError>?>(null)
            val first = logger.addOrFail(
                BatchRecorder("first", onClose = { fromFirst.value = logger.close(3.seconds) }),
            )
            val _ = logger.addOrFail(BatchRecorder("second", onClose = { val _ = logger.close(3.seconds) }))

            val _ = inTime { first.close(9.seconds) }

            // It cannot wait for itself, but the second closed in time.
            assertEquals(first.closeFailed(SinkError.TimedOut(0)), fromFirst.value)
        }

    @Test
    fun `a close whose entries another close dropped says so when the sink's close hangs`() = runTest {
        val writing = Gate()
        val sink = BatchRecorder(
            "hangs",
            onBatch = { writing.await(20.seconds) },
            onClose = { release.await(20.seconds) },
        )
        val installed = logger.addOrFail(sink)
        log.i { "being written" }
        eventually { sink.calls == 1 }
        repeat(2) { log.i { "queued" } }
        val waiting = app.async { logger.close(3.seconds) }
        eventually { installed.isWaitedFor }
        assertEquals(installed.closeFailed(SinkError.TimedOut(3)), logger.close(timeout))
        writing.open()

        assertEquals(installed.closeFailed(SinkError.TimedOut(2)), waiting.await())
    }

    @Test
    fun `a flush cut off after everything was written says so`() = runTest {
        val writing = Gate()
        val sink = Recorder(onWrite = { writing.await(20.seconds) })
        val installed = logger.addOrFail(sink)
        log.i { "entry" }
        eventually { sink.attempts == 1 }
        installed.beforeWaiting = {
            writing.open()
            release.await(20.seconds)
        }

        assertEquals(Ok(Flushed.FullyWritten), inTime { logger.flush(timeout) })
    }

    /** An app's own error, whose members hang or throw as told. */
    private class AppError(
        private val onCompare: () -> Unit = {},
        private val onPrint: () -> Unit = {},
    ) : ResultError {
        override fun equals(other: Any?): Boolean {
            onCompare()
            return this === other
        }

        override fun hashCode(): Int {
            onCompare()
            return 1
        }

        override fun toString(): String {
            onPrint()
            return "AppError"
        }
    }

    private class FailsToClose(
        override val name: String,
        private val error: SinkError,
    ) : LogSink {
        override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> = Ok(Unit)

        override fun close(): EmptyResult<SinkError> = Err(error)
    }

    @Test
    fun `no equals or hashCode of an app's error holds up a close`() = runTest {
        val error = SinkError.Dropped(AppError(onCompare = { release.await(20.seconds) }))
        val removed = FailsToClose("fails", error)
        val installed = logger.addOrFail(removed)
        logger.removeOrFail(removed)
        eventually { installed.isDone }
        val _ = logger.addOrFail(FailsToClose("fails", error))
        val _ = logger.addOrFail(FailsToClose("fails too", error))

        val errors = inTime { logger.close(timeout) }.errorOrNull()?.errors.orEmpty()
        assertEquals(setOf("fails", "fails too"), errors.keys)
        assertSame(error, errors.getValue("fails").single())

        inTime { log.i { "goes on" } }
        assertEquals(Ok(Flushed.FullyWritten), inTime { logger.flush() })
    }

    @Test
    fun `an app's error that cannot be printed leaves its sink writing and is printed once`() = runTest {
        val prints = atomic(0)
        val error = AppError(
            onPrint = {
                val _ = prints.incrementAndGet()
                error("cannot be printed")
            },
        )
        val sink = Recorder(
            onFailure = SinkFailure.Drop(backoff = Duration.ZERO),
            failWith = { attempt, _ -> if (attempt <= 3) SinkError.Dropped(error) else null },
        )
        val _ = logger.addOrFail(sink)

        repeat(3) { log.i { "fails" } }
        log.i { "goes in" }
        val _ = logger.awaitFlushed()

        assertEquals("goes in", sink.messages.last())
        assertEquals(1, prints.value)
        assertEquals(listOf("kern.logger: sink \"recorder\" failed: <error threw IllegalStateException>"), reports)
    }

    @Test
    fun `a removed sink whose error hangs as it is printed is abandoned`() = runTest {
        val error = SinkError.Dropped(AppError(onPrint = { release.await(20.seconds) }))
        val sink = Recorder("hangs", failWith = { _, _ -> error })
        val installed = logger.addOrFail(sink)
        log.i { "fails" }
        eventually { installed.health.value.failures == 1L }
        logger.removeOrFail(sink)

        eventually { installed.state.value == SinkState.Done.Abandoned }
        assertEquals(
            Err(CloseError(mapOf("hangs" to listOf(SinkError.Lost(1))))),
            inTime { logger.close(timeout) },
        )
    }
}
