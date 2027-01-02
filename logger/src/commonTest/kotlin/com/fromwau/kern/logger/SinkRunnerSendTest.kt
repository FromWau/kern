package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.becomesTrue
import com.fromwau.kern.test.support.eventually
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest

/** A sink that suspends, run for real: when its entries go out, and what a call that hangs or fails leads to. */
class SinkRunnerSendTest {
    @Test
    fun `entries wait for a full batch`() = runTest {
        val remote = SendRecorder(batch = 3)
        val test = RunnerUnderTest(remote.sink)

        test.log("1", "2")
        assertFalse(becomesTrue(timeout = moment) { remote.sent.isNotEmpty() })
        test.log("3")

        eventually { remote.landed == listOf("1", "2", "3") }
        assertEquals(1, remote.sent.size)
    }

    @Test
    fun `entries go out once they have gathered long enough`() = runTest {
        val remote = SendRecorder(gather = 20.milliseconds)
        val test = RunnerUnderTest(remote.sink)

        test.log("1", "2")

        eventually { remote.sentMessages == listOf(listOf("1", "2")) }
        // The next one gathers anew.
        test.log("3")
        eventually { remote.landed == listOf("1", "2", "3") }
    }

    @Test
    fun `a flush a close and a removal cut the gathering short`() = runTest {
        val remote = SendRecorder(gather = 1.minutes)
        val test = RunnerUnderTest(remote.sink)

        test.log("1")
        assertEquals(FlushEnd.Settled, test.flush())
        test.log("2")
        assertEquals(Ok(Unit), test.close())
        test.log("3")
        test.remove()

        eventually { test.runner.isDead }
        assertEquals(listOf(listOf("1"), listOf("2"), listOf("3")), remote.sentMessages)
    }

    @Test
    fun `only the pieces of a send run inside the sink`() = runTest {
        val host = HostRecorder()
        val goOn = CompletableDeferred<Unit>()
        val seen = atomic(emptyList<Boolean>())
        val remote = SendRecorder(gather = Duration.ZERO) { _, _ ->
            seen.value += host.isInside
            goOn.await()
            seen.value += host.isInside
            null
        }
        val test = RunnerUnderTest(remote.sink, host = host)
        test.log("1")
        eventually { seen.value.size == 1 && !host.isInside }

        val _ = goOn.complete(Unit)

        assertEquals(FlushEnd.Settled, test.flush())
        assertEquals(listOf(true, true), seen.value)
    }

    @Test
    fun `a send that takes too long is cancelled and fails`() = runTest {
        val remote = SendRecorder(gather = Duration.ZERO, timeout = 20.milliseconds) { call, _ ->
            if (call == 1) awaitCancellation() else null
        }
        val test = RunnerUnderTest(remote.sink)
        test.log("1")

        assertEquals(FlushEnd.Settled, test.flush())

        assertEquals(mapOf(DropCause.FAILED to 1L), test.health.droppedBy)
        assertEquals(SinkError.Dropped(SendTimedOut(20.milliseconds)), test.health.lastError)
    }

    @Test
    fun `a CancellationException of its own is a failure like any throw`() = runTest {
        val remote = SendRecorder(gather = Duration.ZERO) { call, _ ->
            if (call == 1) throw CancellationException("mine") else null
        }
        val test = RunnerUnderTest(remote.sink)
        test.log("1")
        assertEquals(FlushEnd.Settled, test.flush())
        test.log("2")
        assertEquals(FlushEnd.Settled, test.flush())

        assertEquals(listOf("threw: mine"), test.host.events)
        assertEquals("2", remote.landed.last())
    }

    @Test
    fun `a warning before a full batch goes alone`() = runTest {
        val remote = SendRecorder(batch = 2)
        val test = RunnerUnderTest(remote.sink)
        raise(test.runner.noRoom, 0)

        test.log("1", "2")
        assertEquals(FlushEnd.Settled, test.flush())

        assertEquals(listOf(listOf("warning without a number"), listOf("1", "2")), remote.sent.map { it.shown })
    }

    @Test
    fun `a removed sink is let go of in a send that hangs and closed once that ends`() = runTest {
        val goOn = CompletableDeferred<Unit>()
        val remote = SendRecorder(batch = 1, gather = Duration.ZERO) { _, _ ->
            goOn.await()
            refused
        }
        val test = RunnerUnderTest(remote.sink)
        test.log("1", "2")
        eventually { remote.sent.size == 1 }

        test.remove(moment)

        eventually { "ended" in test.host.events }
        assertEquals(SinkState.Done.Abandoned, test.runner.state.value)
        assertEquals(mapOf(DropCause.CLOSED to 2L), test.health.droppedBy)
        assertEquals(
            listOf("lost: was let go of in a send that does not return: 2 entries lost", "ended"),
            test.host.events,
        )
        assertEquals(0, remote.closes)
        val _ = goOn.complete(Unit)
        eventually { remote.closes == 1 }
        // What came of the send changes nothing.
        assertEquals(0, test.health.failures)
        assertEquals(1, remote.sent.size)
    }

    @Test
    fun `a close that a send outlasts ends in time and tells what is not written`() = runTest {
        val goOn = CompletableDeferred<Unit>()
        val remote = SendRecorder(batch = 1, gather = Duration.ZERO) { call, _ ->
            if (call == 1) goOn.await()
            null
        }
        val test = RunnerUnderTest(remote.sink)
        test.log("1", "2", "3")
        eventually { remote.sent.size == 1 }

        assertEquals(Err(SinkError.TimedOut(3)), test.close(moment))

        // The one under way may land, and is no loss then.
        assertEquals(mapOf(DropCause.CLOSED to 2L), test.health.droppedBy)
        val _ = goOn.complete(Unit)
        eventually { remote.landed.firstOrNull() == "1" }
        assertEquals(2, test.health.dropped)
    }

    @Test
    fun `a close whose time a warning took tells of the batch it then dropped`() = runTest {
        val isWarned = CompletableDeferred<Unit>()
        val remote = SendRecorder(batch = 1, gather = Duration.ZERO) { _, _ -> null.also { isWarned.await() } }
        val test = RunnerUnderTest(remote.sink)
        test.runner.lostBySink(3, testTime, testTime)
        test.log("one")
        eventually { remote.sent.size == 1 }

        val asked = test.runner.close(within(Duration.ZERO))
        val _ = isWarned.complete(Unit)
        eventually { test.runner.queued == 0 && remote.closes == 1 }

        assertEquals(Err(SinkError.TimedOut(1)), asked?.await())
        assertEquals(listOf(listOf("warning of 3")), remote.sent.map { it.shown })
        assertEquals(mapOf(DropCause.CLOSED to 1L, DropCause.OTHER to 3L), test.health.droppedBy)
    }
}
