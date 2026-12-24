@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.text.InternalKernApi
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlin.time.measureTime
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What reaches a sink late: log calls overtaken by a config change as they offer their entry, and late losses. */
@OptIn(InternalKernApi::class)
class LateOfferThreadedTest {
    private val logger = testLogger()
    private val log = logger.tag("app")
    private val app = CoroutineScope(Dispatchers.IO)
    private val goOn = Gate()
    private val hangs = Gate()

    @AfterTest
    fun cleanup() {
        goOn.open()
        hangs.open()
        app.cancel()
    }

    /** Logs [message] on a thread of its own, which stops right before it offers the entry until [goOn] opens. */
    private suspend fun logStopped(message: String): Job {
        val stopped = CompletableDeferred<Unit>()
        val isFirst = atomic(true)
        logger.beforeOffer = {
            if (isFirst.compareAndSet(expect = true, update = false)) {
                stopped.complete(Unit)
                goOn.await(20.seconds)
            }
        }
        val logging = app.launch { log.i { message } }
        stopped.await()
        return logging
    }

    /** Lets [logging] offer its entry, and checks that the removed [sink] still writes it. */
    private suspend fun assertWritten(logging: Job, sink: Recorder, installed: InstalledSink) {
        val early = withContext(Dispatchers.IO) {
            withTimeoutOrNull(300.milliseconds) { installed.state.first { it is SinkState.Done } }
        }
        assertNull(early, "the sink ended before the last log call that may send to it")

        goOn.open()
        logging.join()

        eventually { installed.state.value == SinkState.Done.Closed }
        assertEquals(listOf("late"), sink.messages)
        assertEquals(0, installed.queued)
        assertEquals(Ok(Unit), logger.awaitClosed())
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
    }

    @Test
    fun `an entry is written when its sink is re-levelled and then removed before it is offered`() = runTest {
        val sink = Recorder("removed")
        val installed = logger.addOrFail(sink)
        val logging = logStopped("late")

        logger.configureOrFail(sink) { SinkConfig(level = LogLevel.WARN) }
        logger.removeOrFail(sink)

        assertWritten(logging, sink, installed)
    }

    @Test
    fun `an entry is written when its sink is removed and added back and removed before it is offered`() = runTest {
        val sink = Recorder("removed")
        val installed = logger.addOrFail(sink)
        val logging = logStopped("late")

        logger.removeOrFail(sink)
        assertEquals(installed, logger.addOrFail(sink))
        logger.removeOrFail(sink)

        assertWritten(logging, sink, installed)
    }

    @Test
    fun `a call that stands still before it offers its entry holds its removed sink open only where none can end`() =
        runTest {
            logger.retireTimeout.store(50.milliseconds)
            val sink = Recorder("removed")
            val installed = logger.addOrFail(sink)
            val logging = logStopped("late")

            logger.removeOrFail(sink)

            if (!mayEndHalfway) return@runTest assertWritten(logging, sink, installed)
            eventually { installed.state.value == SinkState.Done.Closed }
            goOn.open()
            logging.join()
            assertEquals(Err(FlushError.Lost(mapOf("removed" to 1L), emptyMap())), logger.awaitFlushed())
        }

    @Test
    fun `a removed sink is closed though the first watch of its log calls got no thread`() = runTest {
        // Elsewhere it waits for the call, and nothing watches it.
        if (!mayEndHalfway) return@runTest
        logger.retireTimeout.store(200.milliseconds)
        val installed = logger.addOrFail(Recorder("removed"))
        val logging = logStopped("late")
        val isRefusing = atomic(true)
        logger.waiter = Waiter { if (isRefusing.value) error("no thread") else sinkDispatcher() }
        logger.failAt = { step ->
            if (step == Logger.Step.WATCHED && isRefusing.value) {
                val end = TimeSource.Monotonic.markNow() + 5.seconds
                while (!logger.isMendDue.load() && end.hasNotPassedNow()) continue
                isRefusing.value = false
            }
        }

        logger.removeOrFail(installed.sink)

        eventually { installed.state.value == SinkState.Done.Closed }
        goOn.open()
        logging.join()
    }

    @Test
    fun `an entry offered to a sink that was abandoned meanwhile is reported as lost`() = runTest {
        val sink = Recorder("hangs", onWrite = { hangs.await(20.seconds) })
        val _ = logger.addOrFail(sink)
        log.i { "hangs" }
        eventually { sink.attempts == 1 }
        val logging = logStopped("late")
        logger.removeOrFail(sink)
        eventually { logger.abandoned.value.isNotEmpty() && logger.draining.value.isEmpty() }
        assertEquals(Err(FlushError.Lost(mapOf("hangs" to 1L), emptyMap())), logger.awaitFlushed())

        goOn.open()
        logging.join()

        assertEquals(Err(FlushError.Lost(mapOf("hangs" to 1L), emptyMap())), logger.awaitFlushed())
        assertEquals(Err(CloseError(mapOf("hangs" to listOf(SinkError.Lost(2))))), logger.awaitClosed())
    }

    @Test
    fun `what an abandoned sink loses in its own close later is reported as lost`() = runTest {
        val sink = BatchRecorder(
            "hangs",
            onBatch = { hangs.await(20.seconds) },
            onClose = { reportDroppedBySink(3, Clock.System.now(), Clock.System.now()) },
        )
        val installed = logger.addOrFail(sink)
        log.i { "hangs" }
        eventually { sink.calls == 1 }
        logger.removeOrFail(sink)
        eventually { logger.abandoned.value.isNotEmpty() && logger.draining.value.isEmpty() }
        assertEquals(Err(FlushError.Lost(mapOf("hangs" to 1L), emptyMap())), logger.awaitFlushed())

        hangs.open()
        eventually { installed.callsReturned.isCompleted }

        assertEquals(Err(FlushError.Lost(mapOf("hangs" to 3L), emptyMap())), logger.awaitFlushed())
        assertEquals(Err(CloseError(mapOf("hangs" to listOf(SinkError.Lost(4))))), logger.awaitClosed())
    }

    @Test
    fun `an entry offered to a sink closed for good is never kept but reported as lost once`() = runTest {
        val sink = Recorder("closed")
        val installed = logger.addOrFail(sink)
        logger.removeOrFail(sink)
        eventually { installed.isDone && logger.draining.value.isEmpty() }

        repeat(2) {
            val entry = LogEntry(Clock.System.now(), "app", LogLevel.INFO, "late")
            assertNull(installed.offer(entry, waits = null, mayWait = true))
        }

        assertEquals(0, installed.queued)
        assertEquals(Err(FlushError.Lost(mapOf("closed" to 2L), emptyMap())), logger.awaitFlushed())
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        assertEquals(Err(CloseError(mapOf("closed" to listOf(SinkError.Lost(2))))), logger.awaitClosed())
    }

    @Test
    fun `no close flush or configure is held up while sinks come and go`() = runTest {
        // One held up by a busy machine for longer than the tests' short time would be abandoned.
        logger.retireTimeout.store(20.seconds)
        val sinks = List(3) { Recorder("sink $it", capacity = Int.MAX_VALUE) }
        val handles = atomic(emptySet<InstalledSink>())
        val slowest = atomic(Duration.ZERO)
        val end = TimeSource.Monotonic.markNow() + 3.seconds
        logger.beforeOffer = {
            // Widens the moment a change may overtake the call in, and keeps the entries fewer than a sink writes.
            val pause = TimeSource.Monotonic.markNow() + Random.nextInt(400).microseconds
            while (pause.hasNotPassedNow()) continue
        }
        fun repeating(call: () -> Unit): Job = app.launch {
            while (end.hasNotPassedNow()) {
                val took = measureTime(call)
                slowest.update { maxOf(it, took) }
            }
        }

        val running = sinks.map { sink ->
            repeating {
                val _ = logger.configure { it.copy(sinks = it.sinks + ConfiguredSink(sink, allLevels)) }
                handles.update { it + logger.sinks.value }
                logger.configureOrFail(sink) { SinkConfig(level = LogLevel.DEBUG) }
                logger.removeOrFail(sink)
            }
        } + List(2) { repeating { val _ = logger.close() } } +
            List(2) { repeating { val _ = logger.flush() } } +
            List(3) { repeating { log.i { "entry" } } }
        running.joinAll()

        assertTrue(slowest.value < 4.seconds, "a call took ${slowest.value}")
        eventually { logger.draining.value.isEmpty() }
        assertEquals(emptyList(), handles.value.filter { it.queued > 0 })
        assertEquals(Ok(Unit), logger.awaitClosed())
    }
}
