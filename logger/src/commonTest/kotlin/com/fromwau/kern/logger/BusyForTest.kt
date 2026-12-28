@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest

/** How long [InstalledSink.busyFor] says that a call into a sink has run. */
class BusyForTest {
    private val logger = testLogger()
    private val log = logger.tag("app")

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    /** That a call which began after [earliest] and before [latest] is shown as running since then. */
    private fun assertBusySince(earliest: TimeMark, latest: TimeMark, installed: InstalledSink) {
        val atLeast = latest.elapsedNow()
        val busyFor = assertNotNull(installed.busyFor)
        val atMost = earliest.elapsedNow()
        assertTrue(busyFor in atLeast..atMost, "$busyFor, not in $atLeast..$atMost")
    }

    @Test
    fun `a call that does not return shows how long it has run and starts over with the next`() = runTest {
        val answers = List(2) { CompletableDeferred<Unit>() }
        val begun = List(2) { CompletableDeferred<TimeMark>() }
        val remote = SendRecorder(batch = 1, gather = Duration.ZERO, timeout = 1.minutes) { call, _ ->
            begun[call - 1].complete(TimeSource.Monotonic.markNow())
            answers[call - 1].await()
            null
        }
        val installed = logger.addOrFail(remote.sink)
        assertNull(installed.busyFor)

        // It begins between the log call and what the sink does first.
        val logged = TimeSource.Monotonic.markNow()
        repeat(2) { log.i { "line $it" } }
        val first = begun[0].await()
        realDelay(100.milliseconds)
        assertBusySince(logged, first, installed)
        assertEquals(SinkHealth(), installed.health.value)

        val answered = TimeSource.Monotonic.markNow()
        answers[0].complete(Unit)
        assertBusySince(answered, begun[1].await(), installed)

        answers[1].complete(Unit)
        eventually { installed.queued == 0 && installed.busyFor == null }
    }

    @Test
    fun `a sink that waits for its next try is not busy`() = runTest {
        val sink = Recorder("failing", SinkFailure.Retry(10.minutes), failWith = { _, _ -> refused })
        val installed = logger.addOrFail(sink)

        log.i { "line" }

        eventually { installed.health.value.failures == 1L && installed.isAsleep }
        assertNull(installed.busyFor)
    }
}
