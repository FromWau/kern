package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.test.runTest

/** A flush and a close that do the worker's steps on their caller, as no thread can wait. */
class SinkRunnerWebTest {
    private val retryLate = SinkFailure.Retry(never)

    @Test
    fun `a flush that blocks tries a failed write once more at once`() {
        val sink = Recorder(onFailure = retryLate, failWith = { attempt, _ -> if (attempt % 2 == 1) refused else null })
        val test = RunnerUnderTest(sink)
        test.log("1", "2")

        assertEquals(FlushEnd.Settled, test.runner.flush(within(1.seconds)).block())

        assertEquals(listOf("1", "2"), sink.messages)
    }

    @Test
    fun `a flush that blocks gives up on a write that fails twice and the worker goes on with it`() = runTest {
        var isUp = false
        val sink = Recorder(
            onFailure = SinkFailure.Retry(0.1.seconds),
            failWith = { _, _ -> if (isUp) null else refused },
        )
        val test = RunnerUnderTest(sink)
        test.log("1", "2")

        val end = test.runner.flush(within(1.seconds)).block()

        assertEquals(FlushEnd.StillQueued(Pending.GaveUp(2, refused)), end)
        assertEquals(2, sink.attempts)
        isUp = true
        eventually { sink.messages == listOf("1", "2") }
    }

    @Test
    fun `a flush that blocks without time writes nothing`() {
        val sink = Recorder()
        val test = RunnerUnderTest(sink)
        test.log("1")

        assertEquals(
            FlushEnd.StillQueued(Pending.TimedOut(1)),
            test.runner.flush(within(Duration.ZERO)).block(),
        )
        assertEquals(0, sink.attempts)
    }

    @Test
    fun `a flush that blocks begins no write once its time is over`() {
        val time = 0.02.seconds
        val sink = Recorder(
            onWrite = {
                val began = TimeSource.Monotonic.markNow()
                while (began.elapsedNow() < time) {
                    // Spins, as nothing can wait here.
                }
            },
        )
        val test = RunnerUnderTest(sink)
        test.log("1", "2", "3")

        assertEquals(FlushEnd.StillQueued(Pending.TimedOut(2)), test.runner.flush(within(time)).block())
        assertEquals(listOf("1"), sink.messages)
    }

    @Test
    fun `a close that blocks drops what fails twice and closes the sink`() {
        val sink = Recorder(onFailure = retryLate, failWith = { _, _ -> refused })
        val test = RunnerUnderTest(sink)
        test.log("1", "2")

        assertEquals(Err(SinkError.TimedOut(2)), test.runner.close(within(1.seconds)).block())

        assertEquals(1, sink.closes)
        assertEquals(mapOf(DropCause.CLOSED to 2L), test.health.droppedBy)
    }

    /** Throws where the runner catches nothing, as a full stack can, in the call into the app's code number [at]. */
    private fun dyingAt(at: Int): HostRecorder {
        var calls = 0
        return HostRecorder(onInside = { if (++calls == at) throw IllegalStateException("died") })
    }

    @Test
    fun `a write that dies in a flush that blocks is a failed one and the flush goes on`() {
        val sink = Recorder(onFailure = SinkFailure.Drop(Duration.ZERO))
        // The first is the transform.
        val test = RunnerUnderTest(sink, transform = { it }, dyingAt(1))
        test.log("1", "2")

        assertEquals(FlushEnd.Settled, test.runner.flush(within(1.seconds)).block())

        assertNull(test.runner.busyFor)
        assertEquals(listOf("warning of 1", "2"), sink.entries.shown)
        assertEquals(mapOf(DropCause.FAILED to 1L), test.health.droppedBy)
        assertEquals(listOf("threw: died"), test.host.events)
    }

    @Test
    fun `a close that dies in a close that blocks is a failed one`() {
        val sink = BatchRecorder(onClose = { error("broken") })
        // The first is the close, the second the report of what it threw.
        val test = RunnerUnderTest(sink, host = dyingAt(2))

        repeat(2) { assertIs<Err<SinkError>>(test.runner.close(within(1.seconds)).block()) }

        assertNull(test.runner.busyFor)
        assertEquals(1, sink.closes)
    }

    @Test
    fun `a flush that blocks goes on after a worker that died in a call`() = runTest {
        val sink = Recorder(onFailure = SinkFailure.Drop(Duration.ZERO))
        val test = RunnerUnderTest(sink, transform = { it }, dyingAt(1))
        test.log("1")
        eventually { test.failures.isNotEmpty() }
        test.log("2")

        assertEquals(FlushEnd.Settled, test.runner.flush(within(1.seconds)).block())

        assertEquals(listOf("warning of 1", "2"), sink.entries.shown)
    }

    @Test
    fun `a close that blocks of a suspending sink with nothing queued succeeds`() = runTest {
        val remote = SendRecorder()
        val test = RunnerUnderTest(remote.sink)

        assertEquals(Ok(Unit), test.runner.close(within(1.seconds)).block())
        test.log("1")
        assertEquals(FlushEnd.Settled, test.flush())
        assertEquals(Ok(Unit), test.runner.close(within(1.seconds)).block())

        assertEquals(Err(SinkError.TimedOut(1)), test.also { it.log("2") }.runner.close(within(Duration.ZERO)).block())
    }

    @Test
    fun `a flush and a close that block start no send and leave it to the worker`() = runTest {
        val remote = SendRecorder()
        val test = RunnerUnderTest(remote.sink)
        test.log("1", "2")

        assertEquals(FlushEnd.StillQueued(Pending.TimedOut(2)), test.runner.flush(within(1.seconds)).block())
        assertEquals(Err(SinkError.TimedOut(2)), test.runner.close(within(1.seconds)).block())
        assertEquals(0, remote.sent.size)

        assertEquals(Ok(Unit), test.close())
        assertEquals(listOf("1", "2"), remote.landed)
    }
}
