package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlinx.coroutines.test.runTest

/** A sink whose own close cannot be called for want of memory, in the one further try as well. */
class UnmadeCloseJvmTest {
    private val refusalsLeft = AtomicInteger(0)

    /** Has no room for the next [refusalsLeft] pieces of code that run inside the sink. */
    private val host = HostRecorder(
        onInside = { if (refusalsLeft.getAndUpdate { maxOf(it - 1, 0) } > 0) throw OutOfMemoryError(NO_MEMORY) },
    )

    @Test
    fun `a removed sink whose close finds no room twice was never closed and does not say so`() = runTest {
        val remote = SendRecorder(gather = Duration.ZERO)
        val test = RunnerUnderTest(remote.sink, host = host)
        test.log("1")
        eventually { remote.landed.size == 1 }

        refusalsLeft.set(2)
        test.remove()

        eventually { "ended" in host.events }
        assertEquals(0, remote.closes)
        assertEquals(SinkState.Done.Abandoned, test.runner.state.value)
        assertEquals(
            listOf("threw: $NO_MEMORY", "lost: was let go of as its close could not be called: 0 entries lost", "ended"),
            host.events,
        )
        assertTrue(test.runner.isOver)
    }

    @Test
    fun `a removed sink whose warning is lost and whose close then finds no room was never closed`() = runTest {
        val failures = ScopeFailures()
        val remote = SendRecorder(gather = Duration.ZERO)
        val test = RunnerUnderTest(failures.losing(remote, 1), host = host, context = failures::failing)
        test.runner.lostBySink(3, testTime, testTime)

        refusalsLeft.set(1)
        test.remove()

        eventually { test.runner.state.value is SinkState.Done }
        assertEquals(0, remote.closes)
        assertEquals(SinkState.Done.Abandoned, test.runner.state.value)
    }

    @Test
    fun `a close that finds no room twice fails and the next one closes the sink`() = runTest {
        val remote = SendRecorder(gather = Duration.ZERO)
        val test = RunnerUnderTest(remote.sink, host = host)
        test.log("1")
        eventually { remote.landed.size == 1 }

        refusalsLeft.set(2)
        val failed = test.close()

        val error = assertIs<SinkError.Dropped>(assertIs<Err<SinkError>>(failed).error).error
        assertEquals(NO_MEMORY, assertIs<Thrown>(error).throwable.message)
        assertEquals(0, remote.closes)
        assertEquals(Ok(Unit), test.close())
        assertEquals(1, remote.closes)
    }
}
