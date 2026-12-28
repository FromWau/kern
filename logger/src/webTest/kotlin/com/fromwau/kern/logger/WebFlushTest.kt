package com.fromwau.kern.logger

import com.fromwau.kern.logger.test.TestSink
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.result.onError
import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest

@JsName("console")
private external object Console {
    var info: (String) -> Unit
    var debug: (String) -> Unit
}

/** The blocking flush and close where no thread can wait: they write the queues themselves, before they return. */
class WebFlushTest {
    private val logger = testLogger()
    private val log = logger.tag("app")

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    /** What [block] prints to the console before it returns. */
    private fun printedDuring(block: () -> Unit): List<String> {
        val printed = mutableListOf<String>()
        val info = Console.info
        val debug = Console.debug
        Console.info = { printed += it }
        Console.debug = { printed += it }
        try {
            block()
        } finally {
            Console.info = info
            Console.debug = debug
        }
        return printed
    }

    @Test
    fun `flush and close report the entries of a suspending sink as pending and it still sends them`() = runTest {
        val remote = SendRecorder(onSend = { _, _ -> null.also { delay(20.milliseconds) } })
        val installed = logger.addOrFail(remote.sink)

        log.i { "one" }
        assertEquals(Ok(Flushed.StillQueued(mapOf("remote" to Pending.TimedOut(1)))), logger.flush())
        log.i { "two" }
        assertEquals(Err(CloseError.Failed(mapOf("remote" to listOf(SinkError.TimedOut(2))))), logger.close())
        eventually { remote.landed == listOf("one", "two") }

        assertEquals(0, installed.health.value.dropped)
        assertEquals(Ok(Unit), logger.close())
        assertEquals(Ok(Unit), installed.close())
    }

    @Test
    fun `a close gives a failing suspending sink its timeout and then drops what is left`() = runTest {
        val remote = SendRecorder(onFailure = SinkFailure.Retry(50.milliseconds), onSend = { _, _ -> refused })
        val installed = logger.addOrFail(remote.sink)
        log.i { "one" }

        assertEquals(installed.closeFailed(SinkError.TimedOut(1)), logger.close(200.milliseconds))
        assertEquals(1, installed.queued)

        eventually { installed.queued == 0 }
        assertEquals(1, installed.health.value.dropped)
        val attempts = remote.sent.count { call -> call.any { it.message == "one" } }
        assertTrue(attempts > 1, "$attempts attempts in the close's time")
        // The warning about the drop goes out once more with the close, and nothing after that keeps Node running.
        eventually { installed.isAsleep }
        val calls = remote.sent.size
        realDelay(150.milliseconds)
        assertEquals(calls, remote.sent.size)
        val lost = SinkError.Lost(1, refused)
        assertEquals(Err(FlushError.Lost(mapOf("remote" to lost), emptyMap())), logger.flush())
        assertEquals(installed.closeFailed(lost), logger.close())
    }

    private data object BadRequest : ResultError

    @Test
    fun `an entry rejected as flush or close tries it once more is lost and the next is written`() {
        val attempts = mutableMapOf<String, Int>()
        val sink = Recorder(
            "server",
            SinkFailure.Retry(1.minutes),
            failWith = { _, entry ->
                val attempt = attempts.getOrElse(entry.message) { 0 } + 1
                attempts[entry.message] = attempt
                when {
                    !entry.message.startsWith("bad") -> null
                    attempt == 1 -> refused
                    else -> SinkError.Rejected(BadRequest)
                }
            },
        )
        val installed = logger.addOrFail(sink)

        listOf("bad 1", "good 1").forEach { log.i { it } }
        val rejected = SinkError.Rejected(BadRequest)
        assertEquals(Err(FlushError.Lost(mapOf("server" to SinkError.Lost(1, rejected)), emptyMap())), logger.flush())
        listOf("bad 2", "good 2").forEach { log.i { it } }
        assertEquals(installed.closeFailed(SinkError.Lost(2, rejected)), logger.close())

        assertEquals(listOf("good 1", "good 2"), sink.messages.filter { it.startsWith("good") })
        assertEquals(mapOf("bad 1" to 2, "bad 2" to 2), attempts.filterKeys { it.startsWith("bad") })
    }

    @Test
    fun `awaitClosed sends what a suspending sink has and waits for it`() = runTest {
        val remote = SendRecorder(onSend = { _, _ -> null.also { delay(20.milliseconds) } })
        val _ = logger.addOrFail(remote.sink)

        log.i { "one" }

        assertEquals(Ok(Unit), logger.awaitClosed())
        assertEquals(listOf("one"), remote.landed)
    }

    @Test
    fun `awaitClosed gives up on a hung call by its timeout`() = runTest {
        val remote = SendRecorder(onSend = { _, _ -> awaitCancellation() })
        val _ = logger.addOrFail(remote.sink)
        log.i { "one" }

        assertEquals(
            Err(CloseError.Failed(mapOf("remote" to listOf(SinkError.TimedOut(1))))),
            logger.awaitClosed(200.milliseconds),
        )
    }

    // Shadows the global Log, so the snippet closes a logger of this test's own.
    @Suppress("PropertyName")
    private val Log = Logger()

    @Test
    fun `the quick start of the README prints its line before main returns`() {
        var lost: String? = null
        fun println(message: String) {
            lost = message
        }
        val log = Log.tag("Scanner")

        val printed = printedDuring {
            log.i("files" to 412) { "scan complete" }
            log.d { "cache hit" }
            Log.close().onError { failed -> println("log entries lost: ${failed.errors}") }
        }

        assertEquals(null, lost)
        assertContains(printed.single(), "Scanner - scan complete files=412")
    }

    @Test
    fun `flush ends the hold and writes every queue before it returns`() {
        val sink = TestSink()
        val _ = logger.addOrFail(sink)
        logger.holdUntilConfigured()
        logger.tag("boot").i { "held" }
        log.i { "too" }

        assertEquals(Ok(Flushed.FullyWritten), logger.flush())
        assertEquals(listOf("held", "too"), sink.messages)
    }

    @Test
    fun `close writes every queue and closes each sink once`() = runTest {
        val sink = Recorder("first")
        val removed = Recorder("removed")
        val _ = logger.addOrFail(sink)
        val _ = logger.addOrFail(removed)
        repeat(3) { log.i { "entry $it" } }
        logger.removeOrFail(removed)

        assertEquals(Ok(Unit), logger.close())

        assertEquals(List(3) { "entry $it" }, sink.messages)
        assertEquals(List(3) { "entry $it" }, removed.messages)
        eventually { removed.closes == 1 }
        assertEquals(1, sink.closes)
        assertEquals(1, removed.closes)
    }

    @Test
    fun `the close of one sink writes its queue`() {
        val sink = Recorder()
        val installed = logger.addOrFail(sink)
        log.i { "entry" }

        assertEquals(Ok(Unit), installed.close())
        assertEquals(listOf("entry"), sink.messages)
        assertEquals(1, sink.closes)
    }

    @Test
    fun `a Retry write that fails once is tried again at once`() {
        val sink = Recorder(
            onFailure = SinkFailure.Retry(backoff = 1.minutes),
            failWith = { attempt, _ -> refused.takeIf { attempt == 1 } },
        )
        val _ = logger.addOrFail(sink)
        repeat(3) { log.i { "entry $it" } }

        assertEquals(Ok(Unit), logger.close())
        assertEquals(List(3) { "entry $it" }, sink.messages)
    }

    @Test
    fun `a flush whose Retry write fails twice keeps the entries for the worker which writes each once`() = runTest {
        var failing = true
        val sink = Recorder(
            onFailure = SinkFailure.Retry(backoff = 5.milliseconds),
            failWith = { _, _ -> refused.takeIf { failing } },
        )
        val installed = logger.addOrFail(sink)
        repeat(3) { log.i { "entry $it" } }

        val flushed = logger.flush()

        assertEquals(Ok(Flushed.StillQueued(mapOf(installed.name to Pending.GaveUp(3, refused)))), flushed)
        assertEquals(2, sink.attempts)
        failing = false
        eventually { installed.queued == 0 }
        assertEquals(List(3) { "entry $it" }, sink.messages)
        assertEquals(0L, installed.health.value.dropped)
    }

    @Test
    fun `a close whose Retry write fails twice drops what is left and tells a batching sink`() = runTest {
        val sink = BatchRecorder(
            onFailure = SinkFailure.Retry(backoff = 1.minutes),
            failWith = { _, _ -> refused },
        )
        val installed = logger.addOrFail(sink)
        repeat(3) { log.i { "entry $it" } }

        assertEquals(installed.closeFailed(SinkError.TimedOut(3), SinkError.Lost(3, refused)), logger.close())

        assertEquals(3L, installed.health.value.dropped)
        assertEquals(0, installed.queued)
        assertEquals(1, sink.closes)
        eventually { sink.givenUp.isNotEmpty() }
        assertEquals(listOf(List(3) { "entry $it" }), sink.givenUp.map { batch -> batch.map { it.message } }.take(1))
    }

    @Test
    fun `an entry waiting out its backoff is written by a flush and not again by the worker`() = runTest {
        val sink = BatchRecorder(
            onFailure = SinkFailure.Retry(backoff = 50.milliseconds),
            failWith = { call, _ -> refused.takeIf { call == 1 } },
        )
        val installed = logger.addOrFail(sink)
        log.i { "first" }
        eventually { sink.calls == 1 }
        log.i { "second" }

        assertEquals(Ok(Flushed.FullyWritten), logger.flush())
        assertEquals(listOf("first", "second"), sink.batches.flatten().map { it.message })
        realDelay(100.milliseconds)
        log.i { "third" }
        eventually { installed.queued == 0 }

        assertEquals(listOf("first", "second", "third"), sink.batches.flatten().map { it.message })
        assertEquals(emptyList(), sink.givenUp)
    }

    @Test
    fun `a flush from inside a write is refused and calls no sink`() = runTest {
        val inside = mutableListOf<String>()
        var overlaps = 0
        val flushes = mutableListOf<Any>()
        fun flushing(name: String) = Recorder(
            name = name,
            onWrite = {
                if (name in inside) overlaps++
                inside += name
                if (it.message == "start") flushes += logger.flush()
                inside.removeAt(inside.lastIndex)
            },
        )
        val outer = flushing("outer")
        val inner = flushing("inner")
        val _ = logger.addOrFail(outer)
        val _ = logger.addOrFail(inner)
        log.i { "start" }
        log.i { "after" }

        assertEquals(Ok(Flushed.FullyWritten), logger.flush())

        assertEquals(0, overlaps)
        assertEquals(listOf("start", "after"), outer.messages)
        assertEquals(listOf("start", "after"), inner.messages)
        val refusals = listOf<Any>(Err(FlushError.CalledFromSink("outer")), Err(FlushError.CalledFromSink("inner")))
        assertEquals(refusals, flushes)
    }

    @Test
    fun `a close from inside a write leaves every sink that is in a call open`() {
        val closed = mutableListOf<EmptyResult<CloseError>>()
        val closesDuring = mutableListOf<Int>()
        lateinit var outer: Recorder
        val inner = Recorder(
            name = "inner",
            onWrite = {
                closed += logger.close()
                closesDuring += outer.closes
            },
        )
        outer = Recorder(name = "outer", onWrite = { val _ = logger.flush() })
        val _ = logger.addOrFail(outer)
        val _ = logger.addOrFail(inner)
        log.i { "entry" }

        assertEquals(Ok(Flushed.FullyWritten), logger.flush())

        assertEquals(Err(CloseError.CalledFromSink("inner")), closed.single())
        assertEquals(listOf(0), closesDuring)
        assertEquals(listOf("entry"), outer.messages)
    }

    @Test
    fun `a close stops writing at its timeout and drops the rest`() {
        val sink = Recorder(
            onWrite = {
                val until = TimeSource.Monotonic.markNow() + 40.milliseconds
                while (until.hasNotPassedNow()) continue
            },
        )
        val installed = logger.addOrFail(sink)
        repeat(20) { log.i { "entry $it" } }

        val error = assertIs<Err<CloseError>>(logger.close(100.milliseconds)).error

        val errors = assertIs<CloseError.Failed>(error).errors.getValue(sink.name)
        val timedOut = assertIs<SinkError.TimedOut>(errors.first())
        assertEquals(listOf<SinkError>(timedOut, SinkError.Lost(timedOut.pending.toLong())), errors)
        assertTrue(timedOut.pending in 1..19, "$timedOut")
        assertEquals(20, timedOut.pending + sink.messages.count { it.startsWith("entry") })
        assertEquals(timedOut.pending.toLong(), installed.health.value.dropped)
    }

    @Test
    fun `awaitClosed closes every sink once even when their writes take longer than its timeout`() = runTest {
        val sinks = List(3) {
            Recorder(
                "slow $it",
                onWrite = {
                    val until = TimeSource.Monotonic.markNow() + 250.milliseconds
                    while (until.hasNotPassedNow()) continue
                },
            )
        }
        val installed = sinks.map { logger.addOrFail(it) }
        log.i { "entry" }

        val closed = logger.awaitClosed(100.milliseconds)

        eventually { sinks.all { it.closes == 1 } }
        realDelay(50.milliseconds)
        assertEquals(List(3) { 1 }, sinks.map { it.closes })
        // One is written or lost, and what is lost is said.
        val written = sinks.filter { "entry" in it.messages }.map { it.name }.toSet()
        val lost = installed.associate { it.name to it.health.value.dropped }.filterValues { it > 0 }
        assertEquals(sinks.map { it.name }.toSet(), written + lost.keys)
        assertEquals(emptySet(), written intersect lost.keys)
        val said = closed.errorOrNull()?.errors.orEmpty().mapValues { (_, errors) -> errors.last() }
        assertEquals(lost.mapValues { (_, count) -> SinkError.Lost(count) }, said.filterKeys { it in lost })
    }

    @Test
    fun `under Wait a full queue drops at once`() {
        val sink = Recorder(capacity = 2, drop = DropPolicy.Wait(20.seconds))
        val installed = logger.addOrFail(sink)

        repeat(5) { log.i { "entry $it" } }

        assertEquals(3L, installed.health.value.dropped)
        assertEquals(Err(FlushError.Lost(mapOf(sink.name to SinkError.Lost(3)), emptyMap())), logger.flush())
        assertEquals(listOf("entry 3", "entry 4"), sink.messages.filter { it.startsWith("entry") })
    }
}
