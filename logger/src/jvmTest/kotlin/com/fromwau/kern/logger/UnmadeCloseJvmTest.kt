package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlinx.coroutines.test.runTest

/** A sink whose own close cannot be called for want of memory. */
class UnmadeCloseJvmTest {
    private val refusalsLeft = AtomicInteger(0)

    /** Has no room for the next [refusalsLeft] pieces of code that run inside the sink. */
    private val host = HostRecorder(
        onInside = { if (refusalsLeft.getAndUpdate { maxOf(it - 1, 0) } > 0) throw OutOfMemoryError(NO_MEMORY) },
    )

    @Test
    fun `a removed sink whose close finds no room twice is closed by the next call`() = runTest {
        val remote = SendRecorder(gather = Duration.ZERO)
        val test = RunnerUnderTest(remote.sink, host = host)
        test.log("1")
        eventually { remote.landed.size == 1 }

        refusalsLeft.set(2)
        test.remove()

        eventually { refusalsLeft.get() == 0 && test.runner.isBehind }
        assertEquals(0, remote.closes)
        test.runner.catchUp()
        eventually { "ended" in host.events }
        assertEquals(1, remote.closes)
        assertEquals(SinkState.Done.Closed, test.runner.state.value)
        assertTrue(test.runner.isOver)
    }

    @Test
    fun `a removed sink whose warning is lost and whose close then finds no room once is closed`() = runTest {
        val failures = ScopeFailures()
        val remote = SendRecorder(gather = Duration.ZERO)
        val test = RunnerUnderTest(failures.losing(remote, 1), host = host, context = failures::failing)
        test.runner.lostBySink(3, testTime, testTime)

        refusalsLeft.set(1)
        test.remove()

        eventually { test.runner.state.value is SinkState.Done }
        assertEquals(1, remote.closes)
        assertEquals(SinkState.Done.Closed, test.runner.state.value)
    }

    @Test
    fun `a close that finds no room twice ends at its time and the next one closes the sink`() = runTest {
        val remote = SendRecorder(gather = Duration.ZERO)
        val test = RunnerUnderTest(remote.sink, host = host)
        test.log("1")
        eventually { remote.landed.size == 1 }

        refusalsLeft.set(2)

        assertEquals(Err(SinkError.TimedOut(0)), test.close(moment))
        assertEquals(0, remote.closes)
        assertEquals(Ok(Unit), test.close())
        assertEquals(1, remote.closes)
    }

    @Test
    fun `a removed sink whose close finds no room twice is closed at its time though nobody calls`() = runTest {
        val remote = SendRecorder(gather = Duration.ZERO)
        val test = RunnerUnderTest(remote.sink, host = host)
        test.log("1")
        eventually { remote.landed.size == 1 }

        refusalsLeft.set(2)
        test.remove(moment)

        eventually { test.runner.isOver }
        assertEquals(1, remote.closes)
    }

    @Test
    fun `a removed sink whose close finds no room at its time either is closed by the next call`() = runTest {
        val remote = SendRecorder(gather = Duration.ZERO)
        val test = RunnerUnderTest(remote.sink, host = host)
        test.log("1")
        eventually { remote.landed.size == 1 }

        refusalsLeft.set(3)
        test.remove(moment)
        eventually { refusalsLeft.get() == 0 && test.runner.isDead }

        eventually {
            if (test.runner.isBehind) test.runner.catchUp()
            remote.closes == 1
        }
        eventually { test.runner.isOver }
        assertEquals(1, remote.closes)
    }

    @Test
    fun `a removed sink whose worker died and has no other for a lost wake is closed by a later call`() = runTest {
        val remote = SendRecorder(gather = Duration.ZERO)
        val isArmed = AtomicBoolean(false)
        val hasLost = AtomicBoolean(false)
        val isLost = { isArmed.get() && refusalsLeft.get() == 0 && hasLost.compareAndSet(false, true) }
        val test = RunnerUnderTest(remote.sink, host = host, dispatchers = { FailingDispatcher(isLost, {}) })
        test.log("1")
        eventually { remote.landed.size == 1 }

        refusalsLeft.set(1)
        isArmed.set(true)
        test.remove(moment)
        eventually { hasLost.get() && test.runner.isDead }

        eventually {
            if (test.runner.isBehind) test.runner.catchUp()
            remote.closes == 1
        }
        eventually { test.runner.isOver }
    }

    @Test
    fun `a batch whose second try alone finds no room is retried though the warning before it was refused`() = runTest {
        val remote = SendRecorder(
            onFailure = SinkFailure.Retry(moment),
            gather = Duration.ZERO,
        ) { call, _ ->
            // The report of the refusal, and the send of the batch alone.
            if (call == 1) refusalsLeft.set(2)
            if (call == 1) SinkError.Rejected(NotTaken) else null
        }
        val test = RunnerUnderTest(remote.sink, host = host)
        test.runner.lostBySink(3, testTime, testTime)

        test.log("1")
        eventually { refusalsLeft.get() == 0 && test.runner.queued == 0 }

        test.log("2")
        eventually { "2" in remote.landed }
        assertTrue("1" in remote.landed, "sent: ${remote.sentMessages}, lost: ${test.health.droppedBy}")
    }
}
