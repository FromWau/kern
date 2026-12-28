package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.eventually
import kotlin.coroutines.CoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/** A sink that is removed while no task can start, as where no thread can be had, ends once one can again. */
class RefusedRemovalTest {
    // Before the logger, which asks for a dispatcher as it is made.
    private val isRefusing = atomic(false)
    private val logger = testLogger(retireTimeout = 300.milliseconds, dispatchers = ::refusingDispatcher)
    private val log = logger.tag("app")
    private val mayEnd = CompletableDeferred<Unit>()

    private fun refusingDispatcher(): CoroutineDispatcher {
        val behind = sinkDispatcher()
        return object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (isRefusing.value) error("no thread")
                behind.dispatch(context, block)
            }
        }
    }

    @AfterTest
    fun cleanup() {
        isRefusing.value = false
        val _ = mayEnd.complete(Unit)
        logger.removeAll()
    }

    private fun removeRefused(sink: LogSink) {
        isRefusing.value = true
        logger.removeOrFail(sink)
        isRefusing.value = false
    }

    private suspend fun assertEndsWithTheNextFlush(sink: Recorder, removed: InstalledSink) {
        removeRefused(sink)

        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())

        eventually { removed.state.value == SinkState.Done.Closed }
        assertEquals(1, sink.closes)
        assertEquals(Ok(Unit), logger.awaitClosed(1.seconds))
        val _ = logger.addOrFail(sink)
    }

    @Test
    fun `one that was written to is closed by the next flush`() = runTest {
        val sink = Recorder()
        val removed = logger.addOrFail(sink)
        log.i { "one" }
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        eventually { removed.isAsleep }

        assertEndsWithTheNextFlush(sink, removed)
        assertEquals(listOf("one"), sink.messages)
    }

    @Test
    fun `one that was never written to is closed by the next flush`() = runTest {
        val sink = Recorder()

        assertEndsWithTheNextFlush(sink, logger.addOrFail(sink))
    }

    @Test
    fun `one that was never written to is closed by the next close`() = runTest {
        val sink = Recorder()
        val removed = logger.addOrFail(sink)
        removeRefused(sink)

        assertEquals(Ok(Unit), logger.awaitClosed(1.seconds))

        eventually { removed.state.value == SinkState.Done.Closed }
        assertEquals(1, sink.closes)
    }

    @Test
    fun `one that was never written to is closed by the next log call`() = runTest {
        val sink = Recorder()
        val removed = logger.addOrFail(sink)
        val _ = logger.addOrFail(Recorder("other"))
        removeRefused(sink)

        log.i { "to the other" }

        eventually { removed.state.value == SinkState.Done.Closed }
    }

    @Test
    fun `a configure by a collector of its state is not undone by the one that removed it`() = runTest {
        val kept = Recorder("kept")
        val removed = Recorder("removed")
        val _ = logger.addOrFail(kept, SinkConfig(LogLevel.INFO))
        val installed = logger.addOrFail(removed)
        val collecting = CoroutineScope(Dispatchers.Unconfined).launch {
            val _ = installed.state.first { it != SinkState.Active }
            logger.configureOrFail(kept) { SinkConfig(LogLevel.ERROR) }
        }

        isRefusing.value = true
        logger.configure { LoggerConfig(listOf(ConfiguredSink(kept, SinkConfig(LogLevel.WARN)))) }.assertSuccess()
        isRefusing.value = false
        val _ = logger.awaitFlushed()
        eventually { collecting.isCompleted }

        val handle = logger.sinks.value.single()
        val shown = listOf(logger.config.value.sinks.single().config, handle.config.value, handle.runner.config)
        assertEquals(List(3) { LogLevel.ERROR }, shown.map { it.level })
    }

    @Test
    fun `one that hangs is let go of in the end after the next log call`() = runTest {
        val remote = SendRecorder("remote", batch = 1, timeout = 10.milliseconds) { _, _ ->
            withContext(NonCancellable) { mayEnd.await() }
            null
        }
        val removed = logger.addOrFail(remote.sink)
        val _ = logger.addOrFail(Recorder("other"))
        log.i { "hangs" }
        val _ = logger.awaitFlushed(50.milliseconds)
        eventually { remote.sent.size == 1 }
        removeRefused(remote.sink)

        log.i { "to the other" }

        eventually { removed.state.value == SinkState.Done.Abandoned }
    }
}
