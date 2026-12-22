@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.logger.test.TestSink
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class BoundFieldsThreadedTest {
    private val reports = mutableListOf<String>()
    private val logger = testLogger(reports)

    // Not the scope of a test, which would wait for a thread that hangs. IO, since the calls block their threads.
    private val background = CoroutineScope(Dispatchers.IO)

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    @Test
    fun `an entry gets its fields while another thread runs a fields block`() = runTest {
        val sink = TestSink()
        val _ = logger.addOrFail(sink)
        val entered = Gate()
        val release = Gate()
        val slow = logger.tag("slow").fields {
            entered.open()
            release.await()
            mapOf("from" to "slow")
        }
        val quick = logger.tag("quick").fields { mapOf("from" to "quick") }

        val slowCall = async(Dispatchers.Default) { slow.i { "slow" } }
        entered.await()
        quick.i { "quick" }
        release.open()
        slowCall.await()
        val _ = logger.awaitFlushed()

        assertEquals(listOf<Any?>("quick", "slow"), sink.received.map { it.fields["from"] })
    }

    /** Whether [block], on a thread of its own, returns within seconds. */
    private suspend fun returns(block: () -> Unit): Boolean {
        val call = background.async { block() }
        return withContext(Dispatchers.Default) { withTimeoutOrNull(5.seconds) { call.await() } } != null
    }

    @Test
    fun `a fields block that waits for the only thread of a pool where the logger logs returns`() = runTest {
        val sink = TestSink()
        val _ = logger.addOrFail(sink)
        val single = Dispatchers.IO.limitedParallelism(1)
        val runs = atomic(0)
        lateinit var log: TaggedLogger
        log = logger.tag("app").fields {
            val _ = runs.incrementAndGet()
            val user = runBlocking {
                withContext(single) {
                    log.i { "looking up" }
                    "ada"
                }
            }
            mapOf("user" to user)
        }

        assertTrue(returns { log.i("order" to 7) { "paid" } }, "the log call hangs after ${runs.value} runs")
        val _ = logger.awaitFlushed()

        assertEquals(1, runs.value)
        assertEquals(
            listOf(
                "looking up" to mapOf<String, Any?>("fields" to FIELDS_SKIPPED),
                "paid" to mapOf<String, Any?>("user" to "ada", "order" to 7),
            ),
            sink.received.map { it.message to it.fields },
        )
        assertContains(reports.single(), "an entry tagged \"app\" lacks the fields of a fields block")
    }

    @Test
    fun `two loggers whose fields blocks wait for each other on other threads both return`() = runTest {
        val sink = TestSink()
        val _ = logger.addOrFail(sink)
        lateinit var first: TaggedLogger
        val second = logger.tag("second").fields {
            runBlocking { withContext(Dispatchers.IO) { first.i { "from second" } } }
            mapOf("second" to true)
        }
        first = logger.tag("first").fields {
            runBlocking { withContext(Dispatchers.IO) { second.i { "from first" } } }
            mapOf("first" to true)
        }

        assertTrue(returns { first.i { "start" } }, "the log call hangs")
        val _ = logger.awaitFlushed()

        assertEquals(
            listOf<Pair<String, Map<String, Any?>>>(
                "from second" to mapOf("fields" to FIELDS_SKIPPED),
                "from first" to mapOf("second" to true),
                "start" to mapOf("first" to true),
            ),
            sink.received.map { it.message to it.fields },
        )
    }

    @Test
    fun `every entry of many threads logging at the same time has its fields`() = runTest {
        val sink = Recorder(capacity = 200_000)
        val _ = logger.addOrFail(sink)
        // A thread of a busy machine may stand still for longer than a call waits by default.
        logger.fieldsWait = 1.hours
        val next = atomic(0)
        val log = logger.tag("app").fields { mapOf("run" to next.incrementAndGet()) }

        withContext(Dispatchers.IO) {
            repeat(32) { launch { repeat(2_000) { log.i { "entry" } } } }
        }
        val _ = logger.awaitFlushed(30.seconds)

        assertEquals(64_000, sink.entries.size)
        assertEquals(64_000, sink.entries.mapNotNullTo(mutableSetOf()) { it.fields["run"] }.size)
        assertEquals(emptyList(), reports)
    }

    /** Logs through [log] on a thread of its own, and returns once that call waits for a run of the fields block. */
    private suspend fun callThatWaits(log: TaggedLogger, message: String): Deferred<Boolean> {
        val waits = Gate()
        logger.beforeFieldsWait = { waits.open() }
        val call = background.async { returns { log.i { message } } }
        waits.await()
        return call
    }

    @Test
    fun `a call that finds the fields block running gets its fields as soon as that run is over`() = runTest {
        val sink = TestSink()
        val _ = logger.addOrFail(sink)
        // Longer than the calls get to return, so the end of the run must wake them.
        logger.fieldsWait = 1.hours
        val block = HeldBlock()
        val log = logger.tag("app").fields(block::read)

        val held = block.hold { log.i { "held" } }
        val waiting = List(2) { callThatWaits(log, "waiting") }
        block.release.open()

        assertTrue(waiting.awaitAll().all { it }, "a waiting call does not return")
        held.await()
        val _ = logger.awaitFlushed()
        assertEquals(List<Any?>(3) { "ada" }, sink.received.map { it.fields["user"] })
        assertEquals(emptyList(), reports)
    }

    @Test
    fun `calls that waited for the same run of a fields block then run it at the same time`() = runTest {
        val sink = TestSink()
        val _ = logger.addOrFail(sink)
        logger.fieldsWait = 1.hours
        val entered = Gate()
        val release = Gate()
        val runs = atomic(0)
        val bothInside = Gate()
        val log = logger.tag("app").fields {
            when (runs.incrementAndGet()) {
                1 -> {
                    entered.open()
                    release.await()
                }

                2 -> bothInside.await()
                3 -> bothInside.open()
            }
            mapOf("together" to bothInside.isOpen)
        }

        val held = background.async { log.i { "held" } }
        entered.await()
        val waiting = List(2) { callThatWaits(log, "waiting") }
        release.open()
        held.await()

        assertTrue(waiting.awaitAll().all { it }, "a waiting call does not return")
        val _ = logger.awaitFlushed()
        assertEquals(
            listOf<Any?>(true, true),
            sink.received.filter { it.message == "waiting" }.map { it.fields["together"] },
        )
    }

    @Test
    fun `calls that waited on every thread of a pool return when the fields block needs that pool`() = runTest {
        val _ = logger.addOrFail(TestSink())
        val threads = 4
        val pool = Dispatchers.IO.limitedParallelism(threads)
        val entered = Gate()
        val release = Gate()
        val isFirst = atomic(true)
        val log = logger.tag("app").fields {
            if (isFirst.compareAndSet(expect = true, update = false)) {
                entered.open()
                release.await()
                mapOf("user" to "ada")
            } else {
                runBlocking { withContext(pool) { mapOf("user" to "ada") } }
            }
        }
        val allWait = Gate()
        val waits = atomic(0)
        logger.beforeFieldsWait = { if (waits.incrementAndGet() == threads) allWait.open() }

        val held = background.async { log.i { "held" } }
        entered.await()
        val calls = List(threads) { background.async(pool) { log.i { "waiting" } } }
        allWait.await()
        release.open()

        val returned = withContext(Dispatchers.Default) { withTimeoutOrNull(5.seconds) { (calls + held).awaitAll() } }
        assertTrue(returned != null, "${calls.count { it.isCompleted }} of $threads calls returned")
    }

    @Test
    fun `no more than three threads run a fields block at the same time`() = runTest {
        val _ = logger.addOrFail(TestSink())
        logger.fieldsWait = 1.hours
        val block = HeldBlock()
        val inside = atomic(0)
        val most = atomic(0)
        val runs = atomic(0)
        val threeInside = Gate()
        val log = logger.tag("app").fields {
            val now = inside.incrementAndGet()
            most.update { maxOf(it, now) }
            val _ = block.read()
            if (now == 3) threeInside.open()
            if (runs.incrementAndGet() > 1) threeInside.await()
            // Gives a thread too many the time to come in as well.
            runBlocking { delay(20.milliseconds) }
            val _ = inside.decrementAndGet()
            emptyMap()
        }

        val held = block.hold { log.i { "held" } }
        val waiting = List(12) { callThatWaits(log, "waiting") }
        block.release.open()

        assertTrue(waiting.awaitAll().all { it }, "a waiting call does not return")
        held.await()
        assertEquals(3, most.value)
    }

    @Test
    fun `a call that gave up on one fields block does not wait for the next and does not blame it`() = runTest {
        val blocks = List(2) { HeldBlock() }
        val hanging = FieldsBlock(blocks.first()::read)
        val healthy = FieldsBlock(blocks.last()::read)
        val held = listOf(hanging, healthy).zip(blocks) { bound, block ->
            block.hold { val _ = BoundFields(listOf(bound)).with(emptyMap(), noWait(), onThrow = {}, onSkip = {}) }
        }
        var waits = 0
        var skips = 0
        fun log(vararg bound: FieldsBlock): Map<String, Any?> = BoundFields(bound.toList()).with(
            own = emptyMap(),
            wait = FieldsWait(1.milliseconds, onWait = { waits++ }),
            onThrow = {},
            onSkip = { skips++ },
        )

        assertEquals(mapOf<String, Any?>("fields" to FIELDS_SKIPPED), log(hanging, healthy))
        assertEquals(1 to 1, waits to skips, "waits to reports")
        val _ = log(healthy)
        assertEquals(2 to 2, waits to skips, "waits to reports once the healthy block hangs too")

        blocks.forEach { it.release.open() }
        held.awaitAll()
    }

    private fun noWait() = FieldsWait(ZERO, onWait = null)

    /** Whether a call waits for [run], which is under way for good. */
    private fun waitsFor(run: FieldsRun): Boolean {
        var waits = false
        assertFalse(FieldsWait(1.milliseconds, onWait = { waits = true }).untilOver(listOf(run), onTimeUp = {}))
        return waits
    }

    @Test
    fun `a call does not wait for a run that a call gave up on more than a second before`() {
        val run = FieldsRun(FieldsBlock { emptyMap() }, outer = null)

        assertTrue(waitsFor(run), "waits for a run that no call gave up on")
        assertNotNull(run.givenUpAt)
        val halfASecondAgo = TimeSource.Monotonic.markNow() - 500.milliseconds
        run.givenUpAt = halfASecondAgo
        assertTrue(waitsFor(run), "waits for a run that a call gave up on half a second before")
        assertEquals<TimeMark?>(halfASecondAgo, run.givenUpAt, "the first call that gave up counts")
        run.givenUpAt = TimeSource.Monotonic.markNow() - 1.seconds
        assertFalse(waitsFor(run), "waits for a run that a call gave up on a second before")
    }

    @Test
    fun `a call does not wait for a run that a thousand threads wait for`() {
        val run = FieldsRun(FieldsBlock { emptyMap() }, outer = null)
        val thread = currentParkableThread()

        run.waiting.store(List(999) { thread })
        assertTrue(waitsFor(run), "waits beside 999 others")
        run.waiting.store(List(1_000) { thread })
        assertFalse(waitsFor(run), "waits beside 1000 others")
    }

    @Test
    fun `a call that waits for one run of its fields block after the other gives up when its time is up`() {
        val runs = List(50) { FieldsRun(FieldsBlock { emptyMap() }, outer = null) }
        // Each run ends long before the limit, and all of them long after it.
        val wait = FieldsWait(
            500.milliseconds,
            onWait = {
                val _ = background.launch {
                    runs.forEach {
                        delay(100.milliseconds)
                        it.isOver = true
                        it.wakeWaiting()
                    }
                }
            },
        )

        assertFalse(wait.untilOver(runs, onTimeUp = {}))
    }

    @Test
    fun `an entry of a call that waited too long is logged without the fields and later ones have them`() = runTest {
        val sink = TestSink()
        val _ = logger.addOrFail(sink)
        val block = HeldBlock()
        val log = logger.tag("app").fields(block::read)

        val held = block.hold { log.i { "held" } }
        repeat(2) { log.i("order" to 7) { "skipped" } }
        logger.fieldsWait = 1.hours
        val waiting = callThatWaits(log, "waiting")
        block.release.open()
        assertTrue(waiting.await(), "the waiting call does not return")
        held.await()
        val _ = logger.awaitFlushed()

        val received = sink.received.groupBy({ it.message }, { it.fields })
        val skipped = mapOf<String, Any?>("fields" to FIELDS_SKIPPED, "order" to 7)
        assertEquals(listOf(skipped, skipped), received["skipped"])
        assertEquals(listOf(mapOf<String, Any?>("user" to "ada")), received["waiting"])
        assertContains(
            reports.single(),
            "after the 100ms a call waits for all of its fields blocks. The block is slow, waits for another thread, " +
                "or needs a lock that a thread holds",
        )
    }

    @Test
    fun `a run of a fields block that never ends keeps no thread that gave up on it`() {
        val run = FieldsRun(FieldsBlock { emptyMap() }, outer = null)

        repeat(3) { assertFalse(FieldsWait(1.milliseconds, onWait = null).untilOver(listOf(run), onTimeUp = {})) }

        assertEquals(emptyList(), run.waiting.load())
    }

    /** A fields block whose first run goes on until [release]. */
    private inner class HeldBlock {
        val release = Gate()
        private val entered = Gate()
        private val isFirst = atomic(true)

        fun read(): Map<String, Any?> {
            if (isFirst.compareAndSet(expect = true, update = false)) {
                entered.open()
                release.await(20.seconds)
            }
            return mapOf("user" to "ada")
        }

        /** Runs [call] on a thread of its own, and returns once it is inside the block. */
        fun hold(call: () -> Unit): Deferred<Unit> = background.async { call() }.also { entered.await() }
    }
}
