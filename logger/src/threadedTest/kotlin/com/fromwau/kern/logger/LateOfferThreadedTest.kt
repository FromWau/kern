@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlin.time.measureTime
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Log calls overtaken by a config change as they offer their entry. */
class LateOfferThreadedTest {
    private val goOn = Gate()

    // Null for no thread that is to stop. The dispatcher of a sink runs on the thread of the log call that wakes it.
    private val stopped = atomic<CompletableDeferred<Unit>?>(null)
    private val logger = testLogger(retireTimeout = 1.seconds, dispatchers = ::stoppingDispatcher)
    private val log = logger.tag("app")
    private val app = CoroutineScope(Dispatchers.IO)

    private fun stoppingDispatcher(): CoroutineDispatcher {
        val behind = sinkDispatcher()
        return object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                stopped.getAndSet(null)?.let {
                    val _ = it.complete(Unit)
                    goOn.await(20.seconds)
                }
                behind.dispatch(context, block)
            }
        }
    }

    @AfterTest
    fun cleanup() {
        goOn.open()
        app.cancel()
    }

    /** Logs [message] on a thread of its own, which stops as it wakes a sink before that of [addLate]. */
    private suspend fun logStopped(message: String): Job {
        val hasStopped = CompletableDeferred<Unit>()
        stopped.value = hasStopped
        val logging = app.launch { log.i { message } }
        hasStopped.await()
        return logging
    }

    /** Adds [sink] behind one that a log call wakes first. */
    private fun addLate(sink: LogSink): InstalledSink {
        val _ = logger.addOrFail(Recorder("woken first"))
        return logger.addOrFail(sink)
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
        val installed = addLate(sink)
        val logging = logStopped("late")

        logger.configureOrFail(sink) { SinkConfig(level = LogLevel.WARN) }
        logger.removeOrFail(sink)

        assertWritten(logging, sink, installed)
    }

    @Test
    fun `a call that stands still before it offers its entry holds its removed sink open for its time at most`() =
        runTest {
            val sink = Recorder("removed")
            val installed = addLate(sink)
            val logging = logStopped("late")

            logger.removeOrFail(sink)

            eventually { installed.state.value == SinkState.Done.Closed }
            goOn.open()
            logging.join()
            assertEquals(emptyList(), sink.messages)
            assertEquals(1, installed.health.value.dropped)
        }

    @Test
    fun `no close flush or configure is held up while sinks come and go`() = runTest {
        // One held up by a busy machine for longer than the tests' short time would be abandoned.
        val logger = testLogger(retireTimeout = 20.seconds)
        val log = logger.tag("app")
        val sinks = List(3) { Recorder("sink $it", capacity = Int.MAX_VALUE) }
        val handles = atomic(emptySet<InstalledSink>())
        val slowest = atomic(Duration.ZERO)
        val end = TimeSource.Monotonic.markNow() + 3.seconds
        fun repeating(call: () -> Unit): Job = app.launch {
            while (end.hasNotPassedNow()) {
                val took = measureTime(call)
                slowest.update { maxOf(it, took) }
            }
        }

        val running = sinks.map { sink ->
            repeating {
                val _ = logger.configureHere { it.copy(sinks = it.sinks + ConfiguredSink(sink, allLevels)) }
                handles.update { it + logger.sinks.value }
                logger.configureOrFail(sink) { SinkConfig(level = LogLevel.DEBUG) }
                logger.removeOrFail(sink)
            }
        } + List(2) { repeating { val _ = logger.close() } } +
            List(2) { repeating { val _ = logger.flush() } } +
            List(3) {
                repeating {
                    log.i { "entry" }
                    // Keeps the entries fewer than a sink writes.
                    val pause = TimeSource.Monotonic.markNow() + Random.nextInt(400).microseconds
                    while (pause.hasNotPassedNow()) continue
                }
            }
        running.joinAll()

        assertTrue(slowest.value < 4.seconds, "a call took ${slowest.value}")
        eventually { handles.value.all { it.isDone } }
        assertEquals(emptyList(), handles.value.filter { it.queued > 0 })
        assertEquals(Ok(Unit), logger.awaitClosed())
    }
}
