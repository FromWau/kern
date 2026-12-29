package com.fromwau.kern.logger

import com.fromwau.kern.test.support.becomesTrue
import com.fromwau.kern.test.support.eventually
import java.lang.ref.WeakReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest

/** What a send that the coroutine library loses leaves in memory. */
class LostSendMemoryJvmTest {
    private val failures = ScopeFailures()

    private fun logged(test: RunnerUnderTest): WeakReference<LogEntry> {
        val entry = testEntry("lost")
        val _ = test.runner.offer(entry)
        return WeakReference(entry)
    }

    @Test
    fun `the batch of a lost send leaves memory once another worker goes on`() = runTest {
        // Short, as the library's timer keeps the send until its time is over.
        val remote = SendRecorder(gather = Duration.ZERO, timeout = 50.milliseconds)
        val test = RunnerUnderTest(failures.losing(remote, 1), context = failures::failing)

        val lost = logged(test)
        eventually { test.health.failures == 1L }
        test.log("behind")
        assertEquals(FlushEnd.Settled, test.flush())

        val isGone = becomesTrue(timeout = 5.seconds) {
            System.gc()
            lost.get() == null
        }
        assertTrue(isGone, "the lost entry is still in memory")
        assertEquals(listOf("behind"), remote.landed.takeLast(1))
        // The sink itself is still in use.
        assertEquals(SinkState.Active, test.runner.state.value)
    }
}
