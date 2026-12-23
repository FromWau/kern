package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/** Once the time of a close is over, a suspending sink gets no new call for what was queued before. */
class LateWarningTest {
    private val logger = testLogger()
    private val log = logger.tag("app")

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    @Test
    fun `a warning is not sent once the time of the close is over and goes with the next entry`() = runTest {
        var isHanging = true
        val remote = SendRecorder(
            gather = 1.milliseconds,
            timeout = 200.milliseconds,
            onSend = { _, _ -> if (isHanging) awaitCancellation() else null },
        )
        val installed = logger.addOrFail(remote.sink)
        log.i { "one" }

        assertEquals(installed.closeFailed(SinkError.TimedOut(1)), logger.awaitClosed(100.milliseconds))

        eventually { installed.queued == 0 && !installed.isCloseAsked && installed.isAsleep }
        realDelay(50.milliseconds)
        assertEquals(listOf(listOf("one")), remote.sentMessages)
        isHanging = false
        log.i { "two" }
        assertIs<Ok<*>>(logger.awaitFlushed())
        assertEquals(listOf("dropped 1 entry", "two"), remote.landed.map { it.substringBefore(" this sink") })
    }

    @Test
    fun `a sink removed after a close that ran out of time is not called for its warning`() = runTest {
        val remote = SendRecorder(
            gather = 1.milliseconds,
            timeout = 200.milliseconds,
            onSend = { _, _ -> awaitCancellation() },
        )
        val installed = logger.addOrFail(remote.sink)
        log.i { "one" }
        val _ = logger.awaitClosed(100.milliseconds)

        logger.removeOrFail(remote.sink)

        withContext(Dispatchers.Default) { installed.state.first { it is SinkState.Done } }
        assertEquals(listOf(listOf("one")), remote.sentMessages)
        assertEquals(installed.closeFailed(SinkError.Lost(1)), logger.awaitClosed())
    }

    @Test
    fun `a full batch whose warning took the time of the close is dropped and not sent`() = runTest {
        val remote = SendRecorder(batch = 1, onSend = { _, _ -> null.also { delay(250.milliseconds) } })
        val installed = logger.addOrFail(remote.sink)
        val now = now()
        installed.droppedBySink(Gap(3, now, now))
        log.i { "one" }

        assertEquals(
            installed.closeFailed(SinkError.TimedOut(1), SinkError.Lost(3)),
            logger.awaitClosed(100.milliseconds),
        )

        eventually { installed.queued == 0 && !installed.isCloseAsked && installed.isAsleep }
        realDelay(50.milliseconds)
        assertEquals(listOf("dropped 3 entries"), remote.landed.map { it.substringBefore(" this sink") })
        assertEquals(4, installed.health.value.dropped)
        assertEquals(0, installed.health.value.failures)
    }
}
