package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.terminal.Stream
import com.fromwau.kern.terminal.WriteError
import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

/** A flush or close asked for from inside a sink would wait for itself: it is refused at once and does nothing. */
class CalledFromSinkTest {
    private val logger = testLogger()
    private val log = logger.tag("app")
    private val other = Recorder("other", failWith = { _, _ -> refused }, onFailure = SinkFailure.Retry(never))
    private val answers = atomic(emptyList<Result<Any, ResultError>>())

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    /** What every blocking call is to return from inside the sink called [name]. */
    private fun refusals(name: String): List<Result<Any, ResultError>> = listOf(
        Err(FlushError.CalledFromSink(name)),
        Err(CloseError.CalledFromSink(name)),
        Err(CloseError.CalledFromSink(name)),
    )

    private fun askAll(handle: InstalledSink) {
        val got = listOf<Result<Any, ResultError>>(logger.flush(), logger.close(), handle.close())
        answers.update { it + got }
    }

    private fun handleOf(name: String): InstalledSink = logger.sinks.value.single { it.name == name }

    /** Adds [sink] beside another that holds an entry, which a flush or close would write or drop. */
    private suspend fun addBesideHolding(sink: LogSink, transform: ((LogEntry) -> LogEntry?)? = null): InstalledSink {
        val holding = logger.addOrFail(other)
        log.i { "held" }
        eventually { holding.health.value.failures == 1L }
        return logger.addOrFail(sink, transform = transform)
    }

    private suspend fun assertRefused(name: String) {
        eventually { answers.value.size == 3 }
        assertEquals(refusals(name), answers.value)
        assertEquals(1, other.attempts)
        assertEquals(0, other.closes)
        assertEquals(0, handleOf("other").health.value.dropped)
    }

    @Test
    fun `from its write`() = runTest {
        val _ = addBesideHolding(Recorder("asking", onWrite = { askAll(handleOf("other")) }))

        log.i { "asks" }

        assertRefused("asking")
    }

    @Test
    fun `from the write of a batch`() = runTest {
        val _ = addBesideHolding(BatchRecorder("asking", onBatch = { askAll(handleOf("other")) }))

        log.i { "asks" }

        assertRefused("asking")
    }

    @Test
    fun `from its transform`() = runTest {
        val sink = Recorder("asking")
        val _ = addBesideHolding(sink) { entry -> entry.also { askAll(handleOf("other")) } }

        log.i { "asks" }

        assertRefused("asking")
        eventually { sink.messages == listOf("asks") }
    }

    @Test
    fun `from its close`() = runTest {
        val sink = BatchRecorder("asking", onClose = { askAll(handleOf("other")) })
        val installed = addBesideHolding(sink)

        logger.removeOrFail(sink)
        eventually { installed.state.value == SinkState.Done.Closed }

        assertRefused("asking")
        assertEquals(1, sink.closes)
    }

    @Test
    fun `from its send and also where the call suspends`() = runTest {
        val remote = SendRecorder("asking", batch = 1, gather = Duration.ZERO) { _, _ ->
            val got = listOf<Result<Any, ResultError>>(
                logger.awaitFlushed(),
                logger.awaitClosed(),
                handleOf("other").close(),
            )
            answers.update { it + got }
            null
        }
        val _ = addBesideHolding(remote.sink)

        log.i { "asks" }

        assertRefused("asking")
        eventually { remote.landed == listOf("asks") }
    }

    @Test
    fun `from a collector of its health and the entry it logs comes to the sink`() = runTest {
        val sink = Recorder(
            "asking",
            onFailure = SinkFailure.Drop(backoff = Duration.ZERO),
            failWith = { attempt, _ -> refused.takeIf { attempt == 1 } },
        )
        val installed = addBesideHolding(sink)
        val collecting = launch(Dispatchers.Unconfined) {
            val _ = installed.health.first { it.failures > 0 }
            askAll(handleOf("other"))
            log.i { "from the collector" }
        }

        log.i { "fails" }
        collecting.join()

        assertRefused("asking")
        eventually { sink.messages.lastOrNull() == "from the collector" }
    }

    @Test
    fun `from a collector of its state`() = runTest {
        val installed = addBesideHolding(Recorder("asking"))
        val collecting = launch(Dispatchers.Unconfined) {
            val _ = installed.state.first { it == SinkState.Done.Closed }
            askAll(handleOf("other"))
        }

        logger.removeOrFail(installed.sink)
        collecting.join()

        assertRefused("asking")
    }

    @Test
    fun `from a report about the sink`() = runTest {
        val installed = addBesideHolding(Recorder("asking", failWith = { _, _ -> refused }))
        val _ = logger.configure { config ->
            config.copy(
                onReport = { report ->
                    if (report is LoggerReport.SinkFailed && report.sink == installed.name) askAll(handleOf("other"))
                },
            )
        }

        log.i { "fails" }

        assertRefused("asking")
    }

    @Test
    fun `from a report that Node could not write a line of the sink`() = runTest {
        val installed = addBesideHolding(Recorder("asking"))
        val _ = logger.configure { config ->
            config.copy(
                onReport = { report ->
                    val loss = (report as? LoggerReport.EntriesLost)?.loss
                    if (loss is LoggerReport.Loss.NotWritten) askAll(handleOf("other"))
                },
            )
        }

        installed.givenToNode(testEntry("one"), Stream.Out) { answer ->
            answer(WriteError.BrokenPipe(Stream.Out))
            true
        }

        assertRefused("asking")
    }
}
