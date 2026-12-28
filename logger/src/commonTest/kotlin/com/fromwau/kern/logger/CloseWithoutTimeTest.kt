package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest

/** A close with no time drops what is queued, and calls no sink for it. */
class CloseWithoutTimeTest {
    private var logger = testLogger()
    private val log get() = logger.tag("app")

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    /** Goes on with a logger that reports nothing of the sinks before. */
    private fun startAnew() {
        logger.removeAll()
        logger = testLogger()
    }

    /** A sink of one kind that refuses its first call and would take every later one. */
    private class Kind(
        val sink: LogSink,
        val closes: (() -> Int)?,
        val taken: () -> List<LogEntry>,
    )

    // A wait for the next try outlasts every test here, so only a close can cut it short.
    private val retry = SinkFailure.Retry(10.minutes)

    private fun firstRefused(call: Int): SinkError? = refused.takeIf { call == 1 }

    private fun plain(): Kind {
        val sink = Recorder("plain", retry, failWith = { attempt, _ -> firstRefused(attempt) })
        return Kind(sink, { sink.closes }) { sink.entries }
    }

    private fun batching(): Kind {
        val sink = BatchRecorder("batching", retry, failWith = { call, _ -> firstRefused(call) })
        return Kind(sink, { sink.closes }) { sink.batches.flatten() }
    }

    private fun suspending(): Kind {
        val remote = SendRecorder("suspending", retry, gather = Duration.ZERO) { call, _ -> firstRefused(call) }
        return Kind(remote.sink, closes = null) { remote.sent.drop(1).flatten() }
    }

    /** Adds the sink of [kind] with three entries queued, the first of which waits for its next try. */
    private suspend fun addWaiting(kind: Kind): InstalledSink {
        val installed = logger.addOrFail(kind.sink)
        repeat(3) { log.i { "line $it" } }
        eventually { installed.health.value.failures == 1L && installed.isAsleep }
        assertEquals(3, installed.queued)
        return installed
    }

    private fun List<LogEntry>.ofTheApp() = filter { it.tag != INTERNAL_TAG }.map { it.message }

    private suspend fun assertDropsAll(kind: Kind, close: suspend (InstalledSink) -> EmptyResult<CloseError>) {
        val installed = addWaiting(kind)

        val droppedAll = SinkError.Lost(3, refused)
        assertEquals(installed.closeFailed(SinkError.TimedOut(3), droppedAll), close(installed), kind.sink.name)

        installed.awaitIdle()
        assertEquals(emptyList(), kind.taken().ofTheApp(), kind.sink.name)
        assertEquals(3, installed.health.value.dropped, kind.sink.name)
        kind.closes?.let { assertEquals(1, it(), kind.sink.name) }
        assertEquals(installed.closeFailed(droppedAll), logger.awaitClosed(), kind.sink.name)
        assertEquals(emptyList(), kind.taken().ofTheApp(), kind.sink.name)
        startAnew()
    }

    /** The kinds whose blocking close drops at once: on JS and Wasm that of a suspending sink starts none. */
    private fun droppedByBlockingClose() = listOfNotNull(plain(), batching(), if (hasThreads) suspending() else null)

    @Test
    fun `closing one sink with no time writes nothing it had queued`() = runTest {
        droppedByBlockingClose().forEach { kind -> assertDropsAll(kind) { it.close(Duration.ZERO) } }
        droppedByBlockingClose().forEach { kind -> assertDropsAll(kind) { it.close((-1).seconds) } }
    }

    @Test
    fun `closing the logger with no time writes nothing its sinks had queued`() = runTest {
        droppedByBlockingClose().forEach { kind -> assertDropsAll(kind) { logger.close(Duration.ZERO) } }
    }

    @Test
    fun `awaitClosed with no time writes nothing the sinks had queued`() = runTest {
        listOf(plain(), batching(), suspending()).forEach { kind ->
            assertDropsAll(kind) { logger.awaitClosed(Duration.ZERO) }
        }
    }

    @Test
    fun `the warning about what a close with no time dropped is written before the sink closes`() = runTest {
        for (kind in listOf(plain(), batching())) {
            val installed = addWaiting(kind)

            val _ = installed.close(Duration.ZERO)

            installed.awaitIdle()
            assertEquals(listOf<Any?>(3L), kind.taken().map { it.fields["dropped"] }, kind.sink.name)
            assertEquals(1, kind.closes?.invoke(), kind.sink.name)
            startAnew()
        }
    }

    @Test
    fun `an entry logged after a close with no time is written as usual`() = runTest {
        for (kind in listOf(plain(), batching(), suspending())) {
            val _ = addWaiting(kind)
            val _ = logger.awaitClosed(Duration.ZERO)
            log.i { "later" }

            val droppedBefore = mapOf(kind.sink.name to SinkError.Lost(3, refused))
            assertEquals(Err(FlushError.Lost(droppedBefore, emptyMap())), logger.awaitFlushed(), kind.sink.name)
            assertEquals(listOf("later"), kind.taken().ofTheApp(), kind.sink.name)
            startAnew()
        }
    }

    @Test
    fun `a flush that waits while another call closes with no time ends and reports what that dropped`() = runTest {
        val isUnderWay = CompletableDeferred<Unit>()
        val mayEnd = CompletableDeferred<Unit>()
        val remote = SendRecorder("remote", retry, batch = 1, gather = Duration.ZERO) { call, _ ->
            if (call == 1) {
                val _ = isUnderWay.complete(Unit)
                mayEnd.await()
            }
            null
        }
        val installed = logger.addOrFail(remote.sink)
        repeat(3) { log.i { "line $it" } }
        isUnderWay.await()
        val flush = async { logger.awaitFlushed(1.minutes) }
        installed.awaitCaller()

        assertEquals(
            installed.closeFailed(SinkError.TimedOut(3), SinkError.Lost(2)),
            logger.awaitClosed(Duration.ZERO),
        )
        val _ = mayEnd.complete(Unit)

        val lost = Err(FlushError.Lost(mapOf("remote" to SinkError.Lost(2)), emptyMap()))
        assertEquals(lost, flush.await())
        assertEquals(listOf("line 0"), remote.landed.filter { it.startsWith("line") })
        assertEquals(lost, logger.awaitFlushed())
    }

    @Test
    fun `a close with no time and nothing queued is a clean close`() = runTest {
        val sink = Recorder("remote")
        val _ = logger.addOrFail(sink)
        log.i { "one" }
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())

        assertEquals(Ok(Unit), logger.close(Duration.ZERO))

        assertEquals(listOf("one"), sink.messages)
        assertEquals(1, sink.closes)
    }
}
