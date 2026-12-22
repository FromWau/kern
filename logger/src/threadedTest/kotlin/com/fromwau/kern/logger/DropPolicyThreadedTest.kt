package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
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
    private val logger = testLogger()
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

    @Test
    fun `a flush is not over before what was queued ahead of it is written however much is dropped meanwhile`() =
        runTest {
            (val sink, val installed) = fullSink(drop = DropPolicy.Newest)
            withContext(Dispatchers.Default) {
                val flushing = async { logger.flush(10.seconds) }
                delay(100.milliseconds)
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
            delay(100.milliseconds)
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
        (val sink) = fullSink(drop = DropPolicy.Wait(20.seconds))
        withContext(Dispatchers.Default) {
            val waiting = launch { log.i { "waited" } }
            delay(100.milliseconds)
            assertFalse(waiting.isCompleted, "the call did not wait")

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
        (val sink, val installed) = fullSink(drop = DropPolicy.Wait(1.seconds))
        val _ = took { log.i { "waits" } }

        val twenty = took { repeat(20) { log.i { "does not wait" } } }

        assertTrue(twenty < 900.milliseconds, "20 calls waited $twenty")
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
            drop = DropPolicy.Wait(3.seconds),
            onWrite = { if (writes.incrementAndGet() < 200) repeat(3) { log.i { "from $name" } } },
        )
        val _ = logger.addOrFail(chatty("left"))
        val _ = logger.addOrFail(chatty("right"))

        val waited = took {
            log.i { "start" }
            val _ = logger.flush(10.seconds)
            val _ = logger.close(10.seconds)
        }

        assertTrue(waited < 2.seconds, "the sinks held each other up for $waited")
    }

    @Test
    fun `a log call from inside configure does not wait for room`() = runTest {
        val _ = fullSink(drop = DropPolicy.Wait(5.seconds))

        val waited = took {
            val _ = logger.configure { config ->
                log.i { "from inside" }
                config
            }
        }

        assertTrue(waited < 2.seconds, "configure waited $waited under the logger's lock")
    }

    @Test
    fun `a collector resumed in place does not wait for room`() = runTest {
        val removed = Recorder("removed")
        val removedInstalled = logger.addOrFail(removed)
        (val installed) = fullSink(drop = DropPolicy.Wait(5.seconds))
        val collected = atomic(false)
        val collecting = launch(Dispatchers.Unconfined) {
            val _ = removedInstalled.state.first { it != SinkState.Active }
            log.i { "from the collector" }
            collected.value = true
        }

        val waited = took { logger.removeOrFail(removed) }
        val collectedInPlace = collected.value
        collecting.join()

        assertTrue(collectedInPlace, "the collector was not resumed in place")
        assertTrue(waited < 2.seconds, "configure waited $waited")
        assertEquals(1L, installed.health.value.dropped)
    }

    @Test
    fun `a call waiting for room of a removed sink goes on once that sink is abandoned`() = runTest {
        val logger = testLogger(retireTimeout = 300.milliseconds)
        (val sink, val installed) = fullSink(drop = DropPolicy.Wait(15.seconds), logger = logger)
        withContext(Dispatchers.Default) {
            val waiting = async { TimeSource.Monotonic.measureTime { logger.tag("app").i { "waiting" } } }
            delay(100.milliseconds)
            logger.removeOrFail(sink)
            assertTrue(waiting.await() < 5.seconds, "the call waited for an abandoned sink")
        }

        assertEquals(SinkState.Done.Abandoned, installed.state.value)
        assertEquals(3L, installed.health.value.dropped)
    }

    @Test
    fun `a call that waited for a sink removed meanwhile is written before that sink is closed`() = runTest {
        val logger = testLogger(retireTimeout = 10.seconds)
        (val sink, val installed) = fullSink(drop = DropPolicy.Wait(15.seconds), logger = logger)
        withContext(Dispatchers.Default) {
            val waiting = launch { logger.tag("app").i { "waiting" } }
            delay(100.milliseconds)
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

        assertTrue(waited < 2.seconds, "the call waited $waited")
        withContext(Dispatchers.Default) { reporting.await() }
    }

    @Test
    fun `the quiet time of a drop report counts from the last drop and not from the first`() = runTest {
        val reports = mutableListOf<String>()
        val logger = testLogger(reports)
        logger.dropReportQuiet = 400.milliseconds
        (val installed) = fullSink(drop = DropPolicy.LeastSevere, logger = logger)
        logger.tag("app").i { "drops and is reported" }
        realDelay(500.milliseconds)
        logger.tag("app").i { "drops while the write still hangs" }
        release.open()
        eventually { installed.queued == 0 }

        logger.reportFirstDrop(installed.name, "again")

        assertEquals(1, reports.size, "$reports")
    }

    @Test
    fun `an abandoned sink and a close that ran out of time each say what was lost`() = runTest {
        val reports = mutableListOf<String>()
        val logger = testLogger(reports, retireTimeout = 200.milliseconds)
        (val sink = sink, val slow = installed) = fullSink("slow", DropPolicy.LeastSevere, logger)
        val _ = withContext(Dispatchers.Default) { slow.close(50.milliseconds) }
        assertEquals(listOf("kern.logger: sink \"slow\" dropped 1 entry: a close ran out of time"), reports.toList())

        logger.removeOrFail(sink)
        val _ = fullSink("hung", DropPolicy.LeastSevere, logger)
        logger.removeAll()

        val line = "kern.logger: sink \"hung\" was let go of in a write that does not return: 2 entries lost"
        eventually { logger.draining.value.isEmpty() && reports.toList().contains(line) }
    }

    @Test
    fun `a log call into several hung sinks waits once and not once per sink`() = runTest {
        val _ = hungSinks(List(3) { 500.milliseconds })

        val waited = took { log.i { "waits" } }

        assertTrue(waited in 450.milliseconds..1.seconds, "one call waited $waited for three sinks")
    }

    @Test
    fun `a message that throws makes the call wait once for its report and its entry`() = runTest {
        val slow = Recorder(
            capacity = 1,
            drop = DropPolicy.Wait(700.milliseconds),
            onWrite = { release.await(600.milliseconds) },
        )
        val _ = logger.addOrFail(slow)
        log.i { "first" }
        eventually { slow.attempts == 1 }
        log.i { "queued" }

        val waited = took { log.i { error("no message") } }

        assertTrue(waited < 1.seconds, "the call waited $waited")
    }

    @Test
    fun `the report of a throwing message and its entry wait for room in that order`() = runTest {
        (val sink) = fullSink(drop = DropPolicy.Wait(20.seconds))
        withContext(Dispatchers.Default) {
            val waiting = launch { log.i { error("no message") } }
            delay(100.milliseconds)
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
        val _ = fullSink("audit", DropPolicy.Wait(10.seconds))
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
    fun `an idle removed sink is closed while a log call waits for another sink`() = runTest {
        val idle = Recorder("idle")
        val installed = logger.addOrFail(idle)
        val _ = fullSink(drop = DropPolicy.Wait(10.seconds))
        withContext(Dispatchers.Default) {
            val waiting = launch { log.i { "waits" } }
            delay(100.milliseconds)
            logger.removeOrFail(idle)

            eventually { installed.state.value == SinkState.Done.Closed }

            assertFalse(waiting.isCompleted, "the call did not wait for the full sink")
            release.open()
        }
        assertEquals(listOf("first", "queued", "waits"), idle.messages)
        assertEquals(0, idle.writesAfterClose)
    }

    @Test
    fun `a sink's worker does not wait for itself in code resumed in place after awaitClosed`() = runTest {
        val _ = fullSink(drop = DropPolicy.Wait(3.seconds))
        val waited = atomic<Duration?>(null)
        val closing = launch(Dispatchers.Unconfined) {
            val _ = logger.awaitClosed(20.seconds, Dispatchers.Unconfined)
            waited.value = TimeSource.Monotonic.measureTime { repeat(3) { log.i { "after the close $it" } } }
        }

        release.open()
        closing.join()

        assertTrue(waited.value!! < 1.seconds, "the worker waited ${waited.value} for itself")
    }

    @Test
    fun `a call waiting for a sink that is abandoned does not report a full queue`() = runTest {
        repeat(10) { round ->
            val reports = mutableListOf<String>()
            val logger = testLogger(reports, retireTimeout = 50.milliseconds)
            (val sink) = fullSink("hung $round", DropPolicy.Wait(15.seconds), logger)
            withContext(Dispatchers.Default) {
                val waiting = launch { logger.tag("app").i { "waiting" } }
                delay(20.milliseconds)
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
        val short = hungSinks(listOf(10.seconds, 100.milliseconds))[1]
        withContext(Dispatchers.Default) {
            val waiting = launch { log.i { "waits" } }

            eventually { short.health.value.dropped == 1L }

            assertFalse(waiting.isCompleted, "the call did not wait for the longer one")
            release.open()
        }
    }
}
