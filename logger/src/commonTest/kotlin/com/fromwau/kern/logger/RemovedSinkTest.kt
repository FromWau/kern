package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/** A sink that a config change removed: it ends by itself, tells once what it lost, and is free again after that. */
class RemovedSinkTest {
    private val reports = Reports()
    private val logger = testLogger(reports)
    private val log = logger.tag("app")
    private val mayEnd = CompletableDeferred<Unit>()

    @AfterTest
    fun cleanup() {
        val _ = mayEnd.complete(Unit)
        logger.removeAll()
    }

    /** A sink whose first send goes on until [mayEnd] completes, however long the logger gives it. */
    private fun stubborn() = SendRecorder("remote", batch = 1, gather = Duration.ZERO, timeout = 10.milliseconds) {
            call, _ ->
        if (call == 1) withContext(NonCancellable) { mayEnd.await() }
        null
    }

    private fun readd(sink: LogSink) = logger.configureHere {
        it.copy(sinks = it.sinks + ConfiguredSink(sink, allLevels))
    }

    @Test
    fun `configure returns at once and the handle refuses a close from then on`() = runTest {
        val remote = stubborn()
        val installed = logger.addOrFail(remote.sink)
        log.i { "one" }
        eventually { remote.sent.size == 1 }

        val start = TimeSource.Monotonic.markNow()
        logger.removeOrFail(remote.sink)

        assertEquals(true, start.elapsedNow() < 1.seconds)
        assertEquals(installed.closeFailed(SinkError.ClosedAlready), installed.close())
        eventually { installed.state.value == SinkState.Draining }
    }

    @Test
    fun `the same sink is refused while its old handle still writes and is new once that ended`() = runTest {
        val remote = stubborn()
        val old = logger.addOrFail(remote.sink)
        repeat(2) { log.i { "old $it" } }
        eventually { remote.sent.size == 1 }
        logger.removeOrFail(remote.sink)

        assertEquals(Err(ConfigError.StillInUse("remote")), readd(remote.sink))
        assertEquals(emptyList(), logger.sinks.value)

        val _ = mayEnd.complete(Unit)
        eventually { old.isDone }
        val new = logger.addOrFail(remote.sink)
        assertNotSame(old, new)
        assertEquals(0, new.queued)
        assertEquals(SinkHealth(), new.health.value)
        log.i { "new" }
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        assertEquals(listOf("old 0", "old 1", "new"), remote.landed)
    }

    @Test
    fun `the same sink is refused after it was let go of until the call that hung returns`() = runTest {
        val remote = stubborn()
        val old = logger.addOrFail(remote.sink)
        log.i { "hangs" }
        eventually { remote.sent.size == 1 }
        logger.removeOrFail(remote.sink)
        eventually { old.state.value == SinkState.Done.Abandoned }

        assertEquals(Err(ConfigError.StillInUse("remote")), readd(remote.sink))

        val _ = mayEnd.complete(Unit)
        eventually { readd(remote.sink) == Ok(Unit) }
        assertEquals(SinkState.Active, logger.sinks.value.single().state.value)
    }

    @Test
    fun `another sink of the same name is no reason to wait`() = runTest {
        val remote = stubborn()
        val _ = logger.addOrFail(remote.sink)
        log.i { "one" }
        eventually { remote.sent.size == 1 }
        val next = Recorder("remote")

        logger.replaceWith(next)
        log.i { "two" }

        eventually { next.messages == listOf("two") }
    }

    @Test
    fun `what a removed sink lost in all is reported once as it closes and by no later flush or close`() = runTest {
        val sink = Recorder("losing", onFailure = SinkFailure.Drop(Duration.ZERO), failWith = { _, _ -> refused })
        val installed = logger.addOrFail(sink)
        repeat(3) { log.i { "lost $it" } }
        eventually { installed.health.value.dropped == 3L }

        logger.removeOrFail(sink)
        eventually { installed.isDone }

        val told = "kern.logger: sink \"losing\" was removed and closed: 3 entries lost in all"
        eventually { told in reports }
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        assertEquals(Ok(Unit), logger.awaitClosed())
        assertEquals(1, reports.count { it == told })
    }

    @Test
    fun `a flush and a close wait for a removed sink that still writes`() = runTest {
        val remote = SendRecorder("remote", batch = 1, gather = Duration.ZERO) { _, _ ->
            mayEnd.await()
            null
        }
        val _ = logger.addOrFail(remote.sink)
        log.i { "one" }
        eventually { remote.sent.size == 1 }
        logger.removeOrFail(remote.sink)

        assertEquals(
            Ok(Flushed.StillQueued(mapOf("remote" to Pending.TimedOut(1)))),
            logger.awaitFlushed(50.milliseconds),
        )
        val _ = mayEnd.complete(Unit)
        assertEquals(Ok(Unit), logger.awaitClosed())
        assertEquals(listOf("one"), remote.landed)
    }
}
