package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest

/** Once the time of a close is over, a suspending sink gets no new call for what was queued before. */
class LateWarningTest {
    private val reports = Reports()
    private val logger = testLogger(reports)
    private val log = logger.tag("app")

    // Far longer than the closes wait, as a machine that stalls between the two would let the send give up first.
    private val sendTimeout = 1.seconds

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    /** Waits until its first call is under way, so that a close runs out of time in it and not before it. */
    private suspend fun SendRecorder.awaitFirstCall() = eventually { sentMessages.isNotEmpty() }

    @Test
    fun `a warning is not sent once the time of the close is over and goes with the next entry`() = runTest {
        var isHanging = true
        val remote = SendRecorder(
            gather = 1.milliseconds,
            timeout = sendTimeout,
            onSend = { _, _ -> if (isHanging) awaitCancellation() else null },
        )
        val installed = logger.addOrFail(remote.sink)
        log.i { "one" }
        remote.awaitFirstCall()

        assertEquals(installed.closeFailed(SinkError.TimedOut(1)), logger.awaitClosed(100.milliseconds))

        installed.awaitIdle()
        realDelay(50.milliseconds)
        assertEquals(listOf(listOf("one")), remote.sentMessages)
        isHanging = false
        log.i { "two" }
        val lost = mapOf(installed.name to SinkError.Lost(1, SinkError.Dropped(SendTimedOut(sendTimeout))))
        assertEquals(Err(FlushError.Lost(lost, emptyMap())), logger.awaitFlushed())
        assertEquals(listOf("dropped 1 entry", "two"), remote.landed.map { it.substringBefore(" this sink") })
    }

    @Test
    fun `a full batch whose warning took the time of the close is dropped and not sent`() = runTest {
        // Ended by no timer, as one that is late has the close answer before the batch is dropped.
        val isWarned = CompletableDeferred<Unit>()
        val remote = SendRecorder(batch = 1, onSend = { _, _ -> null.also { isWarned.await() } })
        val installed = logger.addOrFail(remote.sink)
        installed.lose(3)
        log.i { "one" }
        remote.awaitFirstCall()

        assertEquals(
            installed.closeFailed(SinkError.TimedOut(1), SinkError.Lost(3)),
            logger.awaitClosed(100.milliseconds),
        )

        val _ = isWarned.complete(Unit)
        installed.awaitIdle()
        realDelay(50.milliseconds)
        assertEquals(listOf("dropped 3 entries"), remote.landed.map { it.substringBefore(" this sink") })
        assertEquals(mapOf(DropCause.CLOSED to 1L, DropCause.OTHER to 3L), installed.health.value.droppedBy)
        assertEquals(0, installed.health.value.failures)
    }
}
