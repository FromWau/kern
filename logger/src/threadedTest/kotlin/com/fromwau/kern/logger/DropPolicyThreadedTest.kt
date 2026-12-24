@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlin.time.measureTime
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/** Full queues while other threads log, wait, flush and close. */
class DropPolicyThreadedTest {
    private val reported = mutableListOf<String>()
    private val logger = testLogger(reported)
    private val log = logger.tag("app")
    private val release = Gate()

    @AfterTest
    fun cleanup() {
        release.open()
        logger.removeAll()
    }

    /** A sink busy writing "first" until [release] opens, with "queued" waiting in its only place. */
    private suspend fun fullSink(
        name: String = "full",
        drop: DropPolicy,
        logger: Logger = this.logger,
    ): FullSink {
        val sink = Recorder(
            name = name,
            capacity = 1,
            drop = drop,
            onWrite = { if (it.message == "first") release.await(20.seconds) },
        )
        val installed = logger.addOrFail(sink)
        logger.tag("app").i { "first" }
        eventually { sink.attempts == 1 }
        logger.tag("app").i { "queued" }
        return FullSink(sink, installed)
    }

    /** One full sink for each of [waits], all of them busy until [release] opens. */
    private suspend fun hungSinks(waits: List<Duration>): List<InstalledSink> {
        val sinks = waits.mapIndexed { index, max ->
            Recorder(
                name = "hung $index",
                capacity = 1,
                drop = DropPolicy.Wait(max),
                onWrite = { release.await(20.seconds) },
            )
        }
        logger.configure { LoggerConfig(sinks.map { ConfiguredSink(it, allLevels) }) }.assertSuccess()
        log.i { "first" }
        eventually { sinks.all { it.attempts == 1 } }
        log.i { "queued" }
        return logger.sinks.value
    }

    private data class FullSink(val sink: Recorder, val installed: InstalledSink)

    /** What the sink wrote, the logger's own warnings aside. */
    private fun Recorder.logged(): List<String> = entries.filter { it.tag != INTERNAL_TAG }.map { it.message }

    private suspend fun took(call: () -> Unit): Duration = withContext(Dispatchers.Default) {
        TimeSource.Monotonic.measureTime(call)
    }

    /** Logs "a", whose wait for room fails at the [failing]th step of it, and then "b", which waits in vain. */
    private suspend fun assertNotPassed(failing: Int) {
        (val sink, val installed) = fullSink(drop = DropPolicy.Wait(20.milliseconds))
        val steps = atomic(0)
        logger.failAt = { if (it == Logger.Step.WAITING && steps.incrementAndGet() == failing) error("full") }
        withContext(Dispatchers.Default) { log.i { "a" } }
        assertEquals(0, installed.waitingCalls)
        withContext(Dispatchers.Default) { log.i { "b" } }
        release.open()
        val _ = logger.awaitFlushed()

        assertEquals(listOf("first", "b"), sink.logged())
        assertEquals(2, installed.health.value.dropped)
    }

    @Test
    fun `a line that can neither wait for room nor take another's counts as dropped`() = runTest {
        (val sink, val installed) = fullSink(drop = DropPolicy.Wait(20.seconds))
        logger.failAt = { if (it == Logger.Step.WAITING || it == Logger.Step.COUNTING) error("full") }
        withContext(Dispatchers.Default) { log.i { "a" } }
        logger.failAt = null
        release.open()
        val _ = logger.awaitFlushed()

        assertEquals(listOf("first", "queued"), sink.logged())
        assertEquals(1, installed.health.value.dropped)
    }

    @Test
    fun `a line whose wait for room cannot be prepared is not passed by the next of its thread`() = runTest {
        assertNotPassed(failing = 1)
    }

    @Test
    fun `a line whose wait for room fails as it begins is not passed by the next of its thread`() = runTest {
        assertNotPassed(failing = 2)
    }

    @Test
    fun `a flush is not over before what was queued ahead of it is written however much is dropped meanwhile`() =
        runTest {
            (val sink, val installed) = fullSink(drop = DropPolicy.Newest)
            withContext(Dispatchers.Default) {
                val flushing = async { logger.flush(10.seconds) }
                eventually { installed.isWaitedFor }
                repeat(5) { log.i { "dropped $it" } }
                delay(100.milliseconds)
                assertFalse(flushing.isCompleted, "the flush returned with two entries unwritten")

                release.open()

                assertEquals(Err(FlushError.Lost(mapOf(installed.name to 5L), emptyMap())), flushing.await())
                assertEquals(listOf("first", "queued"), sink.logged())
            }
        }

    @Test
    fun `a close waits for what was queued ahead of it however much is dropped meanwhile`() = runTest {
        (val sink, val installed) = fullSink(drop = DropPolicy.LeastSevere)
        withContext(Dispatchers.Default) {
            val closing = async { installed.close(10.seconds) }
            eventually { installed.isWaitedFor }
            repeat(5) { log.d { "dropped $it" } }
            delay(100.milliseconds)
            assertFalse(closing.isCompleted, "the close returned with two entries unwritten")

            release.open()

            assertEquals(installed.closeFailed(SinkError.Lost(5)), closing.await())
            assertEquals(listOf("first", "queued"), sink.logged())
            assertEquals(1, sink.closes)
        }
    }

    @Test
    fun `levels mixed from many threads lose only what is counted and keep each thread's order`() = runTest {
        val threads = 8
        val perThread = 3_000
        val sink = Recorder(capacity = 50)
        val installed = logger.addOrFail(sink)
        val levels = listOf(LogLevel.DEBUG, LogLevel.ERROR, LogLevel.INFO, LogLevel.WARN, LogLevel.VERBOSE)

        withContext(Dispatchers.Default) {
            List(threads) { thread ->
                launch {
                    repeat(perThread) { seq ->
                        logger.log("t$thread", levels[seq % levels.size], fields = mapOf("seq" to seq)) { "entry" }
                    }
                }
            }.joinAll()
        }
        val _ = logger.awaitFlushed(10.seconds)

        val written = sink.entries.filter { it.tag != INTERNAL_TAG }
        assertEquals(threads * perThread.toLong(), written.size + installed.health.value.dropped)
        assertEquals(0, installed.queued)
        written.groupBy { it.tag }.forEach { (val thread = key, val entries = value) ->
            val seqs = entries.map { it.fields["seq"] as Int }
            assertEquals(seqs.sorted(), seqs, "$thread's entries arrived out of order")
        }
    }

    @Test
    fun `under Wait many threads logging faster than the sink writes lose nothing and keep their order`() = runTest {
        val threads = 8
        val perThread = 500
        val sink = Recorder(capacity = 4, drop = DropPolicy.Wait(20.seconds))
        val installed = logger.addOrFail(sink)

        withContext(Dispatchers.Default) {
            List(threads) { thread ->
                launch { repeat(perThread) { seq -> logger.tag("t$thread").i("seq" to seq) { "entry" } } }
            }.joinAll()
        }

        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed(10.seconds))
        assertEquals(0L, installed.health.value.dropped)
        repeat(threads) { thread ->
            val seqs = sink.entries.filter { it.tag == "t$thread" }.map { it.fields["seq"] }
            assertEquals(List<Any?>(perThread) { it }, seqs)
        }
    }

    @Test
    fun `under Wait a log call into a full queue goes on as soon as there is room`() = runTest {
        (val sink, val installed) = fullSink(drop = DropPolicy.Wait(20.seconds))
        withContext(Dispatchers.Default) {
            val waiting = launch { log.i { "waited" } }
            eventually { installed.waitingCalls == 1 }

            release.open()
            waiting.join()
        }

        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        assertEquals(listOf("first", "queued", "waited"), sink.messages)
    }

    @Test
    fun `a wait that runs out drops the least severe entry`() = runTest {
        (val sink, val installed) = fullSink(drop = DropPolicy.Wait(200.milliseconds))

        val waited = took { log.e { "error" } }

        assertTrue(waited in 200.milliseconds..5.seconds, "waited $waited")
        assertEquals(1L, installed.health.value.dropped)
        release.open()
        val _ = logger.awaitFlushed()
        assertEquals(listOf("first", "error"), sink.logged())
    }

    @Test
    fun `after one wait that ran out no call waits until the sink takes an entry again`() = runTest {
        (val sink, val installed) = fullSink(drop = DropPolicy.Wait(100.milliseconds))
        val _ = took { log.i { "waits" } }

        val entry = LogEntry(Clock.System.now(), "app", LogLevel.INFO, "does not wait")
        withContext(Dispatchers.Default) {
            repeat(20) { assertNull(installed.offer(entry, waits = null, mayWait = true), "call $it waits") }
        }

        release.open()
        val _ = logger.awaitFlushed()
        eventually { installed.queued == 0 }
        assertTrue(sink.entries.isNotEmpty())
        assertEquals(21L, installed.health.value.dropped)
    }

    @Test
    fun `sinks that log into each other under Wait do not wait for each other`() = runTest {
        val writes = atomic(0)
        fun chatty(name: String) = Recorder(
            name = name,
            capacity = 1,
            drop = DropPolicy.Wait(20.seconds),
            onWrite = { if (writes.incrementAndGet() < 200) repeat(3) { log.i { "from $name" } } },
        )
        val _ = logger.addOrFail(chatty("left"))
        val _ = logger.addOrFail(chatty("right"))

        val waited = took {
            log.i { "start" }
            val _ = logger.flush(10.seconds)
            val _ = logger.close(10.seconds)
        }

        assertTrue(waited < 9.seconds, "the sinks held each other up for $waited")
    }

    @Test
    fun `a log call from inside configure waits for room only as long as any other`() = runTest {
        val _ = fullSink(drop = DropPolicy.Wait(500.milliseconds))

        val waited = took {
            val _ = logger.configure { config ->
                log.i { "from inside" }
                config
            }
        }

        assertTrue(waited in 500.milliseconds..10.seconds, "configure waited $waited")
    }

    @Test
    fun `a log call from a collector waits for room and holds up no other call`() = runTest {
        val removed = Recorder("removed")
        val removedInstalled = logger.addOrFail(removed)
        (val full = installed) = fullSink(drop = DropPolicy.Wait(20.seconds))
        val collecting = launch(Dispatchers.Unconfined) {
            val _ = removedInstalled.state.first { it != SinkState.Active }
            log.i { "from the collector" }
        }

        logger.removeOrFail(removed)

        eventually { full.waitingCalls == 1 }
        assertFalse(collecting.isCompleted, "the collector did not wait")
        release.open()
        collecting.join()
    }

    @Test
    fun `a call waiting for room of a removed sink goes on once that sink is abandoned`() = runTest {
        val logger = testLogger(retireTimeout = 300.milliseconds)
        (val sink, val installed) = fullSink(drop = DropPolicy.Wait(15.seconds), logger = logger)
        withContext(Dispatchers.Default) {
            val waiting = async { TimeSource.Monotonic.measureTime { logger.tag("app").i { "waiting" } } }
            eventually { installed.waitingCalls == 1 }
            logger.removeOrFail(sink)
            assertTrue(waiting.await() < 10.seconds, "the call waited for an abandoned sink")
        }

        // The call goes on as its entry is dropped, just before the sink's state says so.
        assertEquals<SinkState>(SinkState.Done.Abandoned, installed.state.first { it is SinkState.Done })
        assertEquals(3L, installed.health.value.dropped)
    }

    @Test
    fun `a call that waited for a sink removed meanwhile is written before that sink is closed`() = runTest {
        val logger = testLogger(retireTimeout = 20.seconds)
        (val sink, val installed) = fullSink(drop = DropPolicy.Wait(15.seconds), logger = logger)
        withContext(Dispatchers.Default) {
            val waiting = launch { logger.tag("app").i { "waiting" } }
            eventually { installed.waitingCalls == 1 }
            logger.removeOrFail(sink)
            release.open()
            waiting.join()
        }

        eventually { installed.state.value == SinkState.Done.Closed }
        assertEquals(listOf("first", "queued", "waiting"), sink.messages)
        assertEquals(0, sink.writesAfterClose)
    }

    @Test
    fun `a log call that drops does not wait for standard error`() = runTest {
        val reporting = Gate()
        logger.reportFailuresTo {
            reporting.open()
            release.await(20.seconds)
        }
        val _ = fullSink(drop = DropPolicy.LeastSevere)

        val waited = took { log.i { "drops" } }

        assertTrue(waited < 10.seconds, "the call waited $waited")
        withContext(Dispatchers.Default) { reporting.await() }
    }

    @Test
    fun `the quiet time of a drop report counts from the last drop and not from the first`() = runTest {
        val reports = Reports()
        val logger = testLogger(reports)
        logger.dropReportQuiet.store(1500.milliseconds)
        (val installed) = fullSink(drop = DropPolicy.LeastSevere, logger = logger)
        logger.tag("app").i { "drops and is reported" }
        realDelay(1600.milliseconds)
        logger.tag("app").i { "drops while the write still hangs" }
        release.open()
        eventually { installed.queued == 0 }

        logger.reportFirstDrop(installed.name) { LossReport(LoggerReport.Loss.QueueFull(1), "again") }

        assertEquals(1, reports.size, "$reports")
    }

    @Test
    fun `an abandoned sink and a close that ran out of time each say what was lost`() = runTest {
        val reports = Reports()
        val logger = testLogger(reports, retireTimeout = 200.milliseconds)
        (val sink = sink, val slow = installed) = fullSink("slow", DropPolicy.LeastSevere, logger)
        val _ = withContext(Dispatchers.Default) { slow.close(50.milliseconds) }
        val dropped = listOf("kern.logger: sink \"slow\" dropped 1 entry: a close ran out of time")
        eventually { reports.toList() == dropped }

        logger.removeOrFail(sink)
        val _ = fullSink("hung", DropPolicy.LeastSevere, logger)
        logger.removeAll()

        val line = "kern.logger: sink \"hung\" was let go of in a write that does not return: 2 entries lost"
        eventually { logger.draining.value.isEmpty() && reports.toList().contains(line) }
    }

    @Test
    fun `a log call into several hung sinks waits once and not once per sink`() = runTest {
        val _ = hungSinks(List(5) { 1.seconds })

        val waited = took { log.i { "waits" } }

        assertTrue(waited in 950.milliseconds..4.seconds, "one call waited $waited for five sinks")
    }

    @Test
    fun `a message that throws makes the call wait once for its report and its entry`() = runTest {
        val slow = Recorder(
            capacity = 1,
            drop = DropPolicy.Wait(2100.milliseconds),
            onWrite = { release.await(1800.milliseconds) },
        )
        val _ = logger.addOrFail(slow)
        log.i { "first" }
        eventually { slow.attempts == 1 }
        log.i { "queued" }

        val waited = took { log.i { error("no message") } }

        assertTrue(waited < 3.seconds, "the call waited $waited")
    }

    @Test
    fun `the report of a throwing message and its entry wait for room in that order`() = runTest {
        (val sink, val installed) = fullSink(drop = DropPolicy.Wait(20.seconds))
        withContext(Dispatchers.Default) {
            val waiting = launch { log.i { error("no message") } }
            eventually { installed.waitingCalls == 2 }
            release.open()
            waiting.join()
        }

        val _ = logger.awaitFlushed()
        assertEquals(
            listOf(
                "first",
                "queued",
                "the message of an entry tagged \"app\" threw",
                "<message threw IllegalStateException>",
            ),
            sink.messages,
        )
    }

    @Test
    fun `a sink after a full one in the list gets the entry while the call still waits`() = runTest {
        val _ = fullSink("audit", DropPolicy.Wait(20.seconds))
        val console = Recorder("console")
        val _ = logger.addOrFail(console)
        withContext(Dispatchers.Default) {
            val waiting = launch { log.e { "failed" } }

            eventually { console.messages == listOf("failed") }

            assertFalse(waiting.isCompleted, "the call did not wait for the audit sink")
            release.open()
        }
    }

    @Test
    fun `entries dropped while a flush waits start one signal for it at a time`() = runTest {
        (val full = installed) = fullSink(drop = DropPolicy.Newest)
        val signals = atomic(0)
        val signalling = Gate()
        logger.failAt = { step ->
            if (step == Logger.Step.SIGNALLING) {
                val _ = signals.incrementAndGet()
                signalling.await(20.seconds)
            }
        }
        withContext(Dispatchers.Default) {
            val flushing = async { logger.awaitFlushed(20.seconds) }
            eventually { full.isWaitedFor }

            repeat(100) { log.i { "dropped" } }
            eventually { signals.value > 0 }
            delay(100.milliseconds)

            assertEquals(1, signals.value)
            signalling.open()
            release.open()
            assertEquals(Err(FlushError.Lost(mapOf("full" to 100L), emptyMap())), flushing.await())
        }
    }

    @Test
    fun `entries dropped without end while a flush waits signal it at most once a millisecond`() = runTest {
        (val full = installed) = fullSink(drop = DropPolicy.Newest)
        val signals = atomic(0)
        logger.failAt = { if (it == Logger.Step.SIGNALLING) signals.incrementAndGet() }
        withContext(Dispatchers.Default) {
            val flushing = async { logger.awaitFlushed(20.seconds) }
            eventually { full.isWaitedFor }

            val start = TimeSource.Monotonic.markNow()
            while (start.elapsedNow() < 200.milliseconds) log.i { "dropped" }
            val seen = signals.value
            val most = start.elapsedNow() / 1.milliseconds + 1

            assertTrue(seen in 1..most.toInt(), "$seen signals, at most $most are due")
            release.open()
            val _ = flushing.await()
        }
    }

    @Test
    fun `a signal that fails is reported and the next one starts`() = runTest {
        (val full = installed) = fullSink(drop = DropPolicy.Newest)
        val signals = atomic(0)
        logger.failAt = { if (it == Logger.Step.SIGNALLING && signals.incrementAndGet() == 1) error("no room") }
        withContext(Dispatchers.Default) {
            val flushing = async { logger.awaitFlushed(20.seconds) }
            eventually { full.isWaitedFor }

            eventually {
                log.i { "dropped" }
                signals.value >= 2
            }

            eventually { reported.any { "no room" in it } }
            release.open()
            val _ = flushing.await()
        }
    }

    @Test
    fun `an entry that waited for room in vain is counted when dropping one for it fails`() = runTest {
        (val sink, val full = installed) = fullSink(drop = DropPolicy.Wait(50.milliseconds))
        val isDue = atomic(true)
        logger.failAt = { step ->
            if (step == Logger.Step.COUNTING && isDue.getAndSet(false)) error("ran out")
        }

        withContext(Dispatchers.Default) { log.i { "waits" } }

        assertEquals(1, full.health.value.dropped)
        release.open()
        eventually { "queued" in sink.messages }
    }

    @Test
    fun `an idle removed sink is closed while a log call waits for another sink`() = runTest {
        val idle = Recorder("idle")
        val installed = logger.addOrFail(idle)
        (val full = installed) = fullSink(drop = DropPolicy.Wait(20.seconds))
        withContext(Dispatchers.Default) {
            val waiting = launch { log.i { "waits" } }
            eventually { full.waitingCalls == 1 }
            logger.removeOrFail(idle)

            eventually { installed.state.value == SinkState.Done.Closed }

            assertFalse(waiting.isCompleted, "the call did not wait for the full sink")
            release.open()
        }
        assertEquals(listOf("first", "queued", "waits"), idle.messages)
        assertEquals(0, idle.writesAfterClose)
    }

    @Test
    fun `a call waiting for a sink that is abandoned does not report a full queue`() = runTest {
        repeat(10) { round ->
            val reports = Reports()
            val logger = testLogger(reports, retireTimeout = 50.milliseconds)
            (val sink, val installed) = fullSink("hung $round", DropPolicy.Wait(15.seconds), logger)
            withContext(Dispatchers.Default) {
                val waiting = launch { logger.tag("app").i { "waiting" } }
                eventually { installed.waitingCalls == 1 }
                logger.removeOrFail(sink)
                waiting.join()
            }

            eventually { reports.toList().isNotEmpty() }
            assertEquals(
                listOf("kern.logger: sink \"hung $round\" was let go of in a write that does not return: 3 entries lost"),
                reports.toList(),
            )
        }
    }

    @Test
    fun `a short wait ends in its own time while the call still waits for a longer one`() = runTest {
        val short = hungSinks(listOf(20.seconds, 100.milliseconds))[1]
        withContext(Dispatchers.Default) {
            val waiting = launch { log.i { "waits" } }

            eventually { short.health.value.dropped == 1L }

            assertFalse(waiting.isCompleted, "the call did not wait for the longer one")
            release.open()
        }
    }
}
