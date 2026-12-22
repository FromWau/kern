package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlin.time.TimedValue
import kotlin.time.measureTimedValue
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/** A flush or close returns at about its timeout whatever a sink does in its own calls. */
class HangingSinkThreadedTest {
    private val logger = testLogger()
    private val log = logger.tag("app")
    private val released = atomic(false)
    private val release = Gate()
    private val timeout = 300.milliseconds

    @AfterTest
    fun cleanup() {
        letGo()
        logger.removeAll()
    }

    private fun letGo() {
        released.value = true
        release.open()
    }

    /** Hangs in a wait an interrupt can end; [HANG] bounds what a failing test costs. */
    private fun waitForGate() = release.await(HANG)

    /** Hangs where nothing can end it from outside. */
    private fun spin() {
        val since = TimeSource.Monotonic.markNow()
        while (!released.value && since.elapsedNow() < HANG) continue
    }

    private inner class HangingSink(
        override val name: String = "hangs",
        private val inWrite: () -> Unit = {},
        private val inClose: () -> Unit = {},
    ) : LogSink {
        val began = atomic(false)
        val closes = atomic(0)

        override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> {
            began.value = true
            inWrite()
            return Ok(Unit)
        }

        override fun close(): EmptyResult<SinkError> {
            inClose()
            val _ = closes.incrementAndGet()
            return Ok(Unit)
        }
    }

    private suspend fun add(sink: HangingSink, hangsInWrite: Boolean): InstalledSink {
        val installed = logger.addOrFail(sink)
        log.i { "line" }
        eventually { sink.began.value && (hangsInWrite || installed.queued == 0) }
        return installed
    }

    /** Runs [call] off the test's thread and checks that it took about [timeout]. */
    private suspend fun <T> inTime(call: suspend () -> T): T {
        val timed: TimedValue<T> = withContext(Dispatchers.Default) { measureTimedValue { call() } }
        assertTrue(timed.duration < 2.seconds, "the call took ${timed.duration}")
        return timed.value
    }

    private fun hanging(pending: Int): EmptyResult<CloseError> =
        Err(CloseError(mapOf("hangs" to listOf(SinkError.TimedOut(pending)))))

    @Test
    fun `close returns by its timeout when a sink's close waits forever`() = runTest {
        val _ = add(HangingSink(inClose = ::waitForGate), hangsInWrite = false)

        assertEquals(hanging(0), inTime { logger.close(timeout) })
    }

    @Test
    fun `close returns by its timeout when a sink's close spins forever`() = runTest {
        val _ = add(HangingSink(inClose = ::spin), hangsInWrite = false)

        assertEquals(hanging(0), inTime { logger.close(timeout) })
    }

    @Test
    fun `awaitClosed returns by its timeout when a sink's close waits forever`() = runTest {
        val _ = add(HangingSink(inClose = ::waitForGate), hangsInWrite = false)

        assertEquals(hanging(0), inTime { logger.awaitClosed(timeout) })
    }

    @Test
    fun `awaitClosed returns by its timeout when a sink's close spins forever`() = runTest {
        val _ = add(HangingSink(inClose = ::spin), hangsInWrite = false)

        assertEquals(hanging(0), inTime { logger.awaitClosed(timeout) })
    }

    @Test
    fun `the close of one sink returns by its timeout when that sink's close hangs`() = runTest {
        val waits = add(HangingSink(inClose = ::waitForGate), hangsInWrite = false)
        assertEquals(hanging(0), inTime { waits.close(timeout) })

        val spins = add(HangingSink("spins", inClose = ::spin), hangsInWrite = false)
        assertEquals(spins.closeFailed(SinkError.TimedOut(0)), inTime { spins.close(timeout) })
    }

    @Test
    fun `every call returns by its timeout when a sink's write waits forever`() = runTest {
        val installed = add(HangingSink(inWrite = ::waitForGate), hangsInWrite = true)
        val stillQueued = Ok(Flushed.StillQueued(mapOf("hangs" to Pending.TimedOut(1))))

        assertEquals(stillQueued, inTime { logger.flush(timeout) })
        assertEquals(stillQueued, inTime { logger.awaitFlushed(timeout) })
        assertEquals(hanging(1), inTime { logger.close(timeout) })
        assertEquals(hanging(1), inTime { logger.awaitClosed(timeout) })
        assertEquals(hanging(1), inTime { installed.close(timeout) })
    }

    @Test
    fun `every call returns by its timeout when a sink's write spins forever`() = runTest {
        val installed = add(HangingSink(inWrite = ::spin), hangsInWrite = true)
        val stillQueued = Ok(Flushed.StillQueued(mapOf("hangs" to Pending.TimedOut(1))))

        assertEquals(stillQueued, inTime { logger.flush(timeout) })
        assertEquals(stillQueued, inTime { logger.awaitFlushed(timeout) })
        assertEquals(hanging(1), inTime { logger.close(timeout) })
        assertEquals(hanging(1), inTime { logger.awaitClosed(timeout) })
        assertEquals(hanging(1), inTime { installed.close(timeout) })
    }

    @Test
    fun `a flush returns by its timeout while a sink's close hangs`() = runTest {
        val _ = add(HangingSink(inClose = ::spin), hangsInWrite = false)
        val _ = inTime { logger.close(timeout) }
        log.i { "behind the close" }

        val flushed = inTime { logger.flush(timeout) }

        assertEquals(Ok(Flushed.StillQueued(mapOf("hangs" to Pending.TimedOut(1)))), flushed)
    }

    @Test
    fun `a sink that hangs in its close or its write costs the others neither their last line nor their close`() =
        runTest {
            val writes = HangingSink("writes", inWrite = ::waitForGate)
            val before = Recorder("before")
            // Enough of them that waiting for one after the other would use up the grace too.
            val closing = List(4) { HangingSink("closes $it", inClose = ::waitForGate) }
            val after = Recorder("after")
            logger.configure {
                LoggerConfig((listOf(before, writes) + closing + after).map { ConfiguredSink(it, allLevels) })
            }.assertSuccess()
            log.i { "last line" }

            val closed = inTime { logger.close(timeout) }

            assertEquals(
                mapOf("writes" to listOf(SinkError.TimedOut(1))) +
                    closing.associate { it.name to listOf(SinkError.TimedOut(0)) },
                closed.errorOrNull()?.errors,
            )
            assertEquals(listOf("last line"), before.messages)
            assertEquals(listOf("last line"), after.messages)
            assertEquals(1, before.closes)
            assertEquals(1, after.closes)
        }

    @Test
    fun `a sink's close that ends after the logger's close returned is reported nowhere again`() = runTest {
        val sink = HangingSink(inClose = ::waitForGate)
        val installed = add(sink, hangsInWrite = false)
        assertEquals(hanging(0), inTime { logger.close(timeout) })

        letGo()

        eventually { sink.closes.value == 1 }
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        assertEquals(0L, installed.health.value.failures)
        log.i { "goes on" }
        assertEquals(Ok(Unit), inTime { logger.close(5.seconds) })
        assertEquals(2, sink.closes.value)
    }

    @Test
    fun `a removed sink whose close hangs is let go of and closed once`() = runTest {
        val sink = HangingSink(inClose = ::waitForGate)
        val installed = add(sink, hangsInWrite = false)

        logger.removeOrFail(sink)

        eventually { installed.state.value == SinkState.Done.Abandoned }
        assertEquals(Ok(Unit), inTime { logger.close(timeout) })
        letGo()
        eventually { logger.abandoned.value.isEmpty() }
        assertEquals(1, sink.closes.value)
    }

    @Test
    fun `a close from a collector resumed on a sink's worker does not wait for that sink`() = runTest {
        val other = Recorder("other")
        val failing = Recorder("failing", failWith = { _, _ -> refused })
        val installed = logger.addOrFail(failing)
        val _ = logger.addOrFail(other)
        val closed = atomic<TimedValue<EmptyResult<CloseError>>?>(null)
        val collecting = launch(Dispatchers.Unconfined) {
            val _ = installed.health.first { it.failures > 0 }
            closed.value = measureTimedValue { logger.close(3.seconds) }
        }

        log.i { "fails" }
        collecting.join()

        (val result = value, val took = duration) = closed.value!!
        assertTrue(took < 1.seconds, "the close waited $took for its own thread")
        assertEquals(Err(CloseError(mapOf("failing" to listOf(SinkError.TimedOut(1))))), result)
        assertEquals(1, other.closes)
    }

    @Test
    fun `a close from a collector resumed inside configure still ends`() = runTest {
        val removed = Recorder("removed")
        val installed = logger.addOrFail(removed)
        val took = atomic<Duration?>(null)
        val collecting = launch(Dispatchers.Unconfined) {
            val _ = installed.state.first { it != SinkState.Active }
            took.value = measureTimedValue { val _ = logger.close(timeout) }.duration
        }

        inTime { logger.removeOrFail(removed) }
        collecting.join()

        assertTrue(took.value!! < 2.seconds, "the close took ${took.value}")
    }

    @Test
    fun `a close reaches a Retry sink that fails on an entry logged after the close began`() = runTest {
        val sink = Recorder(
            "retrying",
            onFailure = SinkFailure.Retry(backoff = 10.seconds),
            failWith = { _, _ -> refused },
        )
        val installed = logger.addOrFail(sink)
        // Between the close's wait for the queue and its call, so the new entry is not one the close covers.
        installed.beforeCloseCall = {
            log.i { "newer" }
            val _ = runBlockingOrNull { eventually { installed.health.value.failures > 0 } }
        }

        assertEquals(Ok(Unit), inTime { logger.close(1.seconds) })

        assertEquals(1, sink.closes)
        assertEquals(1, installed.queued)
    }

    /** Runs [call] in a runBlocking that has a coroutine of the app's still to run, and checks that it stayed so. */
    private suspend fun <T : Any> besideAnotherCoroutine(call: () -> T): T = inTime {
        val ran = atomic(false)
        runBlockingOrNull {
            coroutineScope {
                val other = launch {
                    ran.value = true
                    waitForGate()
                }
                val result = call()
                assertFalse(ran.value, "the call ran another coroutine on the thread it blocks")
                other.cancel()
                result
            }
        }!!
    }

    @Test
    fun `no blocking call runs the caller's other coroutines while it waits`() = runTest {
        val installed = add(HangingSink(inWrite = ::waitForGate), hangsInWrite = true)

        val flushed = besideAnotherCoroutine { logger.flush(timeout) }
        assertEquals(Ok(Flushed.StillQueued(mapOf("hangs" to Pending.TimedOut(1)))), flushed)
        assertEquals(hanging(1), besideAnotherCoroutine { logger.close(timeout) })
        assertEquals(hanging(1), besideAnotherCoroutine { installed.close(timeout) })
    }

    /** A sink that lost three entries, and whose close is held up until [letGo] before the sink is even asked. */
    private suspend fun addLossy(): InstalledSink {
        val installed = logger.addOrFail(Recorder("lossy", failWith = { _, _ -> refused }))
        repeat(3) { log.i { "lost $it" } }
        eventually { installed.health.value.dropped == 3L }
        installed.beforeCloseCall = ::waitForGate
        return installed
    }

    @Test
    fun `a close that stops waiting for a sink reports what it lost and the next flush does not`() = runTest {
        val installed = addLossy()

        val closed = inTime { logger.close(timeout) }

        assertEquals(mapOf("lossy" to listOf(SinkError.TimedOut(0), SinkError.Lost(3))), closed.errorOrNull()?.errors)
        installed.beforeCloseCall = {}
        letGo()
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
    }

    @Test
    fun `what a cancelled awaitClosed never returned is reported by the next flush`() = runTest {
        val failing = Recorder("removed", failWith = { _, _ -> refused })
        val removed = logger.addOrFail(failing)
        log.i { "lost" }
        eventually { removed.health.value.dropped == 1L }
        logger.removeOrFail(failing)
        eventually { removed.isDone && logger.draining.value.isEmpty() }
        val installed = addLossy()
        val asked = CompletableDeferred<Unit>()
        installed.beforeCloseCall = {
            asked.complete(Unit)
            waitForGate()
        }
        val closing = launch(Dispatchers.Default) { val _ = logger.awaitClosed(20.seconds) }
        asked.await()

        closing.cancelAndJoin()
        letGo()
        // Past the end of the close that nobody waits for any more, which must leave the loss alone.
        eventually { (installed.sink as Recorder).closes == 1 }
        realDelay(100.milliseconds)

        assertEquals(Err(FlushError.Lost(mapOf("lossy" to 3L, "removed" to 1L), emptyMap())), logger.awaitFlushed())
    }

    @Test
    fun `a loss of a sink removed while a close waits for it is reported once`() = runTest {
        val sink = Recorder("removed", failWith = { attempt, _ -> if (attempt == 1) refused else null })
        val installed = logger.addOrFail(sink)
        log.i { "lost" }
        eventually { installed.health.value.dropped == 1L }
        installed.beforeCloseCall = {
            logger.removeOrFail(sink)
            val _ = runBlockingOrNull { eventually { installed.isDone && logger.draining.value.isEmpty() } }
        }

        val closed = inTime { logger.close(5.seconds) }

        assertEquals(mapOf("removed" to listOf<SinkError>(SinkError.Lost(1))), closed.errorOrNull()?.errors)
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
    }

    @Test
    fun `sinks whose close closes the logger do not close each other forever`() = runTest {
        val sinks = List(3) { HangingSink("closes $it", inClose = { val _ = logger.close(20.milliseconds) }) }
        sinks.forEach { val _ = logger.addOrFail(it) }

        val _ = inTime { logger.close(timeout) }

        realDelay(1.seconds)
        val closes = sinks.map { it.closes.value }
        realDelay(1.seconds)
        assertEquals(closes, sinks.map { it.closes.value }, "the sinks still close each other")
    }

    private companion object {
        val HANG = 4.seconds
    }
}
