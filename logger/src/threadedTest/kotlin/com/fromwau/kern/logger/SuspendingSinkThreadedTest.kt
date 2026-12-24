@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

class SuspendingSinkThreadedTest {
    private val logger = testLogger()
    private val log = logger.tag("app")
    private val release = Gate()

    @AfterTest
    fun cleanup() {
        release.open()
        logger.removeAll()
    }

    @Test
    fun `the blocking flush and close send at once and wait for the calls`() {
        val remote = SendRecorder(onSend = { _, _ -> null.also { delay(50.milliseconds) } })
        val _ = logger.addOrFail(remote.sink)

        log.i { "1" }
        assertEquals(Ok(Flushed.FullyWritten), logger.flush())
        log.i { "2" }
        assertEquals(Ok(Unit), logger.close())

        assertEquals(listOf("1", "2"), remote.landed)
    }

    @Test
    fun `close returns by its timeout while a call hangs`() = assertClosesInTime { awaitCancellation() }

    @Test
    fun `close returns by its timeout while a call blocks its thread`() =
        assertClosesInTime { release.await(20.seconds) }

    private fun assertClosesInTime(hang: suspend () -> Unit) {
        val remote = SendRecorder(onSend = { _, _ -> null.also { hang() } })
        val _ = logger.addOrFail(remote.sink)
        log.i { "sent" }
        val started = TimeSource.Monotonic.markNow()

        val closed = logger.close(300.milliseconds)

        assertEquals(Err(CloseError(mapOf("remote" to listOf(SinkError.TimedOut(1))))), closed)
        assertTrue(started.elapsedNow() < 3.seconds, "close took ${started.elapsedNow()}")
    }

    /** [sink] whose [batch] runs [onRead] first, which its worker reads as it gathers and as it takes. */
    private class HookedBatch(sink: SuspendingSink, private val onRead: () -> Unit) : SuspendingSink by sink {
        override val batch: Int
            get() {
                onRead()
                return 256
            }
    }

    @Test
    fun `an entry that comes just as the worker finds nothing to send is gathered too`() {
        val readsWhileIdle = atomic(-1)
        val recorder = SendRecorder()
        val remote = HookedBatch(recorder.sink as SuspendingSink) {
            // The first read is for the look that finds nothing, the second for the take after it.
            if (readsWhileIdle.value >= 0 && readsWhileIdle.incrementAndGet() == 2) log.i { "between" }
        }
        val _ = logger.addOrFail(remote)
        val _ = logger.flush()
        release.await(100.milliseconds)
        readsWhileIdle.value = 0
        // Has the worker look again, with nothing to send.
        val _ = logger.flush()
        release.await(100.milliseconds)

        log.i { "after" }
        assertEquals(Ok(Flushed.FullyWritten), logger.flush())

        assertEquals(1, recorder.sent.size, "${recorder.sentMessages}")
    }

    @Test
    fun `a close asked for as the worker begins to gather does not wait for that`() {
        val isAsking = atomic(false)
        val isAboutToGather = Gate()
        val remote = HookedBatch(SendRecorder().sink as SuspendingSink) {
            if (isAsking.value) {
                isAboutToGather.open()
                release.await(200.milliseconds)
            }
        }
        val installed = logger.addOrFail(remote)
        installed.beforeCloseCall = {
            isAsking.value = true
            log.i { "late" }
            isAboutToGather.await(20.seconds)
        }

        assertEquals(Ok(Unit), logger.close())
    }

    @Test
    fun `a removed sink whose call hangs is let go of`() = runTest {
        val isSending = atomic(false)
        val remote = SendRecorder(timeout = 10.milliseconds, onSend = { _, _ ->
            isSending.value = true
            release.await(20.seconds)
            null
        })
        val installed = logger.addOrFail(remote.sink)
        log.i { "sent" }
        logger.removeOrFail(remote.sink)
        eventually { isSending.value }

        val done = installed.state.first { it is SinkState.Done }

        assertEquals<SinkState>(SinkState.Done.Abandoned, done)
        assertEquals(1, installed.health.value.dropped)
    }

    @Test
    fun `a removed sink gets the whole time for the warning and for the full batch after it`() = runTest {
        val clock = HandClock()
        val logger = testLogger(retireTimeout = 1.seconds)
        logger.callClock.store(clock)
        // Its own timeout and a second is the longer time here, which the two calls together exceed.
        val remote = SendRecorder(batch = 1, timeout = 1.milliseconds, onSend = { call, _ ->
            if (call == 1) return@SendRecorder refused
            clock.advance(600.milliseconds)
            // Time for the stall watch to look, which it does every second at most.
            release.await(1200.milliseconds)
            null
        })
        val installed = logger.addOrFail(remote.sink)
        logger.tag("app").i { "lost" }
        val _ = logger.awaitFlushed()
        logger.tag("app").i { "kept" }

        logger.removeOrFail(remote.sink)

        assertEquals<SinkState>(SinkState.Done.Closed, installed.state.first { it is SinkState.Done })
        assertTrue(remote.landed.first().startsWith("dropped 1 entry"), "${remote.landed}")
        assertEquals("kept", remote.landed.last())
    }

    @Test
    fun `a removed sink let go of in its warning is reported as hung in a send`() = runTest {
        val reports = mutableListOf<String>()
        val logger = testLogger(reports, retireTimeout = 200.milliseconds)
        val remote = SendRecorder(timeout = 1.milliseconds, onSend = { call, _ ->
            if (call == 1) refused else null.also { release.await(20.seconds) }
        })
        val installed = logger.addOrFail(remote.sink)
        logger.tag("app").i { "lost" }
        val _ = logger.awaitFlushed()

        logger.removeOrFail(remote.sink)

        assertEquals<SinkState>(SinkState.Done.Abandoned, installed.state.first { it is SinkState.Done })
        eventually { reports.any { "was let go of in a send that does not return" in it } }
    }

    @Test
    fun `every flush among threads that log cuts the gathering short and nothing is lost`() = runTest {
        val remote = SendRecorder(batch = 7)
        val _ = logger.addOrFail(remote.sink)

        withContext(Dispatchers.Default) {
            coroutineScope {
                repeat(4) { thread ->
                    launch {
                        repeat(300) { round ->
                            log.i { "$thread $round" }
                            if (round % 5 == 0) assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
                        }
                    }
                }
            }
        }

        assertEquals(Ok(Unit), logger.awaitClosed())
        assertTrue(remote.sent.all { it.size <= 7 })
        assertEquals(1_200, remote.landed.toSet().size)
        assertEquals(1_200, remote.landed.size)
        val rounds = remote.landed.map { it.split(" ") }.groupBy({ it.first() }, { it.last().toInt() })
        rounds.values.forEach { assertEquals(it.sorted(), it) }
    }
}
