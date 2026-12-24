@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.eventually
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest

class TransformThreadedTest {
    private val logger = testLogger()
    private val log = logger.tag("app")
    private val began = atomic(false)
    private val release = Gate()

    @AfterTest
    fun cleanup() {
        release.open()
        logger.removeAll()
    }

    private fun hang(entry: LogEntry): LogEntry {
        began.value = true
        release.await(20.seconds)
        return entry.copy(message = "redacted")
    }

    @Test
    fun `a close returns by its timeout while a transform hangs`() = runTest {
        val sink = Recorder("hangs")
        val _ = logger.addOrFail(sink, transform = ::hang)
        log.i { "secret" }
        eventually { began.value }

        assertEquals(
            Err(CloseError(mapOf("hangs" to listOf(SinkError.TimedOut(1))))),
            logger.close(300.milliseconds),
        )
    }

    @Test
    fun `a removed sink let go of in its transform never gets the entry`() = runTest {
        val sink = Recorder("hangs")
        val installed = logger.addOrFail(sink, transform = ::hang)
        log.i { "secret" }
        eventually { began.value }
        logger.removeOrFail(sink)
        val _ = installed.state.first { it == SinkState.Done.Abandoned }

        release.open()
        eventually { sink.closes == 1 }

        assertEquals(0, sink.attempts)
        assertEquals(1, installed.health.value.dropped)
    }

    @Test
    fun `a removed sink writes its whole queue however long its transform takes for all of it`() = runTest {
        val clock = HandClock()
        logger.callClock.store(clock)
        logger.retireTimeout.store(100.milliseconds)
        val sink = BatchRecorder()
        val installed = logger.addOrFail(sink) { entry ->
            began.value = true
            clock.advance(60.milliseconds)
            // Time for the stall watch to look, which it does every 100 ms at most.
            release.await(20.milliseconds)
            entry
        }
        log.i { "first" }
        eventually { began.value }
        (1..20).forEach { log.i { "$it" } }

        logger.removeOrFail(sink)

        assertEquals<SinkState>(SinkState.Done.Closed, installed.state.first { it is SinkState.Done })
        assertEquals(listOf("first") + (1..20).map { "$it" }, sink.batches.flatten().map { it.message })
        assertEquals(0, installed.health.value.dropped)
    }

    @Test
    fun `a removed sink gets the whole time for the warning and for the entry after it`() = runTest {
        val clock = HandClock()
        val logger = testLogger(retireTimeout = 100.milliseconds)
        logger.callClock.store(clock)
        val sink = Recorder(
            onFailure = SinkFailure.Drop(Duration.ZERO),
            failWith = { attempt, _ -> refused.takeIf { attempt == 1 } },
            onWrite = {
                if (it.message != "lost") {
                    clock.advance(60.milliseconds)
                    // Time for the stall watch to look, which it does every 100 ms at most.
                    release.await(250.milliseconds)
                }
            },
        )
        val installed = logger.addOrFail(sink)
        logger.tag("app").i { "lost" }
        val _ = logger.awaitFlushed()
        logger.tag("app").i { "kept" }

        logger.removeOrFail(sink)

        assertEquals<SinkState>(SinkState.Done.Closed, installed.state.first { it is SinkState.Done })
        assertEquals("kept", sink.messages.last())
    }

    @Test
    fun `entries waiting together reach the sink in one batch without the skipped ones`() = runTest {
        val sink = BatchRecorder(onBatch = { batch ->
            if (batch.first().message == "first") {
                began.value = true
                release.await(20.seconds)
            }
        })
        val _ = logger.addOrFail(sink) { entry -> entry.takeIf { it.message != "2" } }
        log.i { "first" }
        eventually { began.value }

        (1..3).forEach { log.i { "$it" } }
        release.open()
        val _ = logger.awaitFlushed()

        assertEquals(listOf(listOf("first"), listOf("1", "3")), sink.batches.map { batch -> batch.map { it.message } })
    }

    @Test
    fun `an entry whose first write failed keeps its object under a transform added since`() = runTest {
        val seen = atomic(emptyList<LogEntry>())
        val sink = Recorder(
            onFailure = SinkFailure.Retry(20.seconds),
            failWith = { attempt, _ -> refused.takeIf { attempt == 1 } },
            onWrite = { seen.value += it },
        )
        val installed = logger.addOrFail(sink)
        log.i { "entry" }
        eventually { installed.health.value.failures == 1L }

        logger.configure { config ->
            config.copy(sinks = config.sinks.map { each -> each.copy(transform = { it.copy(message = "new") }) })
        }.assertSuccess()
        val _ = logger.awaitFlushed()

        assertEquals(listOf("entry", "entry"), seen.value.map { it.message })
    }
}
