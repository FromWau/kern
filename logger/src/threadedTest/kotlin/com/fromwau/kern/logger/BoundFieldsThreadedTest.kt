package com.fromwau.kern.logger

import com.fromwau.kern.logger.test.TestSink
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

class BoundFieldsThreadedTest {
    private val reports = Reports()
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
            "from" to "slow"
        }
        val quick = logger.tag("quick").fields { "from" to "quick" }

        val slowCall = async(Dispatchers.Default) { slow.i { "slow" } }
        entered.await()
        quick.i { "quick" }
        release.open()
        slowCall.await()
        val _ = logger.awaitFlushed()

        assertEquals(listOf<Any?>("quick", "slow"), sink.received.map { it.fields["from"] })
    }

    @Test
    fun `every entry of many threads logging at the same time has its fields`() = runTest {
        val sink = Recorder(capacity = 200_000)
        val _ = logger.addOrFail(sink)
        val next = atomic(0)
        val log = logger.tag("app").fields { "run" to next.incrementAndGet() }

        withContext(Dispatchers.IO) {
            repeat(32) { launch { repeat(2_000) { log.i { "entry" } } } }
        }
        val _ = logger.awaitFlushed(30.seconds)

        assertEquals(64_000, sink.entries.size)
        assertEquals(64_000, sink.entries.mapNotNullTo(mutableSetOf()) { it.fields["run"] }.size)
        assertEquals(emptyList(), reports)
    }

    @Test
    fun `threads that log at the same time run the fields block at the same time`() = runTest {
        val sink = TestSink()
        val _ = logger.addOrFail(sink)
        val threads = 4
        val inside = atomic(0)
        val allInside = Gate()
        val log = logger.tag("app").fields {
            if (inside.incrementAndGet() == threads) allInside.open()
            allInside.await()
            "together" to allInside.isOpen
        }

        List(threads) { background.async { log.i { "entry" } } }.awaitAll()
        val _ = logger.awaitFlushed()

        assertEquals(List<Any?>(threads) { true }, sink.received.map { it.fields["together"] })
    }

    @Test
    fun `a log call gets its fields while another thread hangs in the same fields block`() = runTest {
        val sink = TestSink()
        val _ = logger.addOrFail(sink)
        val block = HeldBlock()
        val log = logger.tag("app").fields(block::addTo)

        val held = block.hold { log.i { "held" } }
        repeat(2) { log.i("order" to 7) { "meanwhile" } }
        val _ = logger.awaitFlushed()

        assertEquals(
            List(2) { "meanwhile" to mapOf<String, Any?>("user" to "ada", "order" to 7) },
            sink.received.map { it.message to it.fields },
        )
        block.release.open()
        held.await()
        assertEquals(emptyList(), reports)
    }

    /** A fields block whose first run goes on until [release]. */
    private inner class HeldBlock {
        val release = Gate()
        private val entered = Gate()
        private val isFirst = atomic(true)

        fun addTo(scope: FieldsScope) {
            if (isFirst.compareAndSet(expect = true, update = false)) {
                entered.open()
                release.await(20.seconds)
            }
            with(scope) { "user" to "ada" }
        }

        /** Runs [call] on a thread of its own, and returns once it is inside the block. */
        fun hold(call: () -> Unit): Deferred<Unit> = background.async { call() }.also { entered.await() }
    }
}
