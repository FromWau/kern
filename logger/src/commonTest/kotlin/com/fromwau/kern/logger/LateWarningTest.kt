package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/** Once the time of a close is over, a suspending sink gets no new call for what was queued before. */
class LateWarningTest {
    private val reports = mutableListOf<String>()
    private val logger = testLogger(reports)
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

    /**
     * A sink whose first call, a warning, takes longer than a close waits. Its worker then counts as stopped for good
     * and another takes its place, and the call returns once [mayReturn] is completed.
     */
    private inner class Outlived {
        val mayReturn = CompletableDeferred<Unit>()
        val hasReturned = atomic(false)
        val remote = SendRecorder(batch = 1, gather = Duration.ZERO, onSend = { call, _ ->
            if (call == 1) {
                delay(250.milliseconds)
                beforeStop()
                val context = currentCoroutineContext()
                // An Error, as the library reports a coroutine that cannot go on.
                context[CoroutineExceptionHandler]!!.handleException(context, Error("stopped"))
                withContext(NonCancellable) { mayReturn.await() }
                hasReturned.value = true
            }
            null
        })
        val installed = logger.addOrFail(remote.sink)
        var beforeStop: () -> Unit = {}

        val warnings: List<String>
            get() = remote.sentMessages.flatten().map { it.substringBefore(" this sink") }

        fun lose(count: Long) {
            val now = now()
            installed.droppedBySink(Gap(count, now, now))
        }

        /** Waits for the new worker to be done, then lets the old one come back. */
        suspend fun goOn() {
            eventually { reports.any { "after its worker failed" in it } }
            eventually { installed.queued == 0 && !installed.isCloseAsked && installed.isAsleep }
            mayReturn.complete(Unit)
            eventually { hasReturned.value }
            realDelay(50.milliseconds)
            // The old worker's call was cancelled as it lost its place, which is no failure of the sink.
            assertEquals(0, installed.health.value.failures)
            assertEquals(emptyList(), reports.filter { "threw" in it })
        }
    }

    @Test
    fun `neither a worker replaced after the time of the close nor the new one sends another warning`() = runTest {
        val sink = Outlived()
        sink.beforeStop = { sink.lose(2) }
        sink.lose(3)

        val _ = logger.awaitClosed(100.milliseconds)
        sink.goOn()

        assertEquals(listOf("dropped 3 entries"), sink.warnings)
        assertEquals(sink.installed.closeFailed(SinkError.Lost(5)), logger.awaitClosed(Duration.ZERO))
        log.i { "one" }
        eventually { sink.installed.queued == 0 }
        assertEquals(listOf("dropped 3 entries", "dropped 2 entries", "one"), sink.warnings)
    }

    @Test
    fun `a full batch whose worker is replaced after the time of the close is counted once and not sent`() = runTest {
        val sink = Outlived()
        sink.lose(3)
        log.i { "one" }

        val _ = logger.awaitClosed(100.milliseconds)
        sink.goOn()

        assertEquals(listOf("dropped 3 entries"), sink.warnings)
        assertEquals(4, sink.installed.health.value.dropped)
        assertEquals(sink.installed.closeFailed(SinkError.Lost(4)), logger.awaitClosed(Duration.ZERO))
    }
}
