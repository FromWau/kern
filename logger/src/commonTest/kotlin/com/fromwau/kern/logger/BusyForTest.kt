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

    @Test
    fun `a call that does not return shows how long it has run and starts over with the next`() = runTest {
        val answers = List(2) { CompletableDeferred<Unit>() }
        val remote = SendRecorder(batch = 1, gather = Duration.ZERO, timeout = 1.minutes) { call, _ ->
            answers[call - 1].await()
            null
        }
        val installed = logger.addOrFail(remote.sink)
        assertNull(installed.busyFor)

        repeat(2) { log.i { "line $it" } }
        eventually { remote.sent.size == 1 }
        realDelay(100.milliseconds)
        val longest = assertNotNull(installed.busyFor)
        assertTrue(longest >= 100.milliseconds, "$longest")
        assertEquals(SinkHealth(), installed.health.value)

        answers[0].complete(Unit)
        eventually { remote.sent.size == 2 }
        assertTrue(assertNotNull(installed.busyFor) < longest)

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
