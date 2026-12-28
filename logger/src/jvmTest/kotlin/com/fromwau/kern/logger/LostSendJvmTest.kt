@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.ThreadContextElement
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/** A send that the coroutine library loses in the sink's own code, as it can on a full heap, and nothing ends. */
class LostSendJvmTest {
    /** Fails the library before it resumes a coroutine, which it then never does. */
    private class FailingBeforePiece :
        AbstractCoroutineContextElement(Key),
        ThreadContextElement<Unit> {
        val isDue = AtomicBoolean(false)

        override fun updateThreadContext(context: CoroutineContext) {
            if (!isDue.compareAndSet(expectedValue = true, newValue = false)) return
            throw OutOfMemoryError("for a test")
        }

        override fun restoreThreadContext(context: CoroutineContext, oldState: Unit) = Unit

        companion object Key : CoroutineContext.Key<FailingBeforePiece>
    }

    private val logger = testLogger(retireTimeout = 50.milliseconds)
    private val log = logger.tag("app")

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    private fun recorder(isLosing: Boolean) =
        SendRecorder(batch = 1, gather = Duration.ZERO, timeout = 20.milliseconds) { _, _ ->
            if (isLosing) {
                val failing = FailingBeforePiece()
                withContext(failing) {
                    failing.isDue.store(true)
                    yield()
                }
            }
            null
        }

    @Test
    fun `a sink whose send was lost stays silent and every flush and close says so in time`() = runTest {
        val remote = recorder(isLosing = true)
        val installed = logger.addOrFail(remote.sink)
        log.i { "lost" }
        eventually { remote.sent.size == 1 }
        log.i { "behind" }
        val timeout = 100.milliseconds
        val queued = Ok(Flushed.StillQueued(mapOf(remote.sink.name to Pending.TimedOut(2))))
        val start = TimeSource.Monotonic.markNow()

        assertEquals(queued, logger.flush(timeout))
        assertEquals(queued, logger.awaitFlushed(timeout))
        val closed = logger.close(timeout)

        assertEquals(installed.closeFailed(SinkError.TimedOut(2), SinkError.Lost(1)), closed)
        assertTrue(start.elapsedNow() < 5.seconds, "took ${start.elapsedNow()}")
        assertEquals(1, remote.sent.size)
        assertEquals(1, installed.queued)
    }

    @Test
    fun `a new sink in the place of one whose send was lost is written to`() = runTest {
        val silent = recorder(isLosing = true)
        val installed = logger.addOrFail(silent.sink)
        log.i { "lost" }
        eventually { silent.sent.size == 1 }

        logger.removeOrFail(silent.sink)
        val fresh = recorder(isLosing = false)
        val _ = logger.addOrFail(fresh.sink)
        log.i { "after" }

        eventually { fresh.landed == listOf("after") }
        eventually { installed.state.value == SinkState.Done.Abandoned }
        assertEquals(1, installed.health.value.dropped)
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
    }
}
