package com.fromwau.kern.logger

import com.fromwau.kern.logger.test.TestSink
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class BoundFieldsThreadedTest {
    private val reports = mutableListOf<String>()
    private val logger = testLogger(reports)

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
        // Not a child of the test, which would wait for a thread that hangs.
        val call = CoroutineScope(Dispatchers.Default).async { block() }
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
        assertEquals(1, reports.count { "a fields block of the logger tagged \"app\"" in it }, "$reports")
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

    @Test
    fun `other threads log without waiting while a fields block that hung on is under way`() = runTest {
        val sink = TestSink()
        val _ = logger.addOrFail(sink)
        val entered = Gate()
        val release = Gate()
        val calls = atomic(0)
        val log = logger.tag("app").fields {
            if (calls.incrementAndGet() == 1) {
                entered.open()
                release.await(20.seconds)
            }
            mapOf("user" to "ada")
        }

        val hanging = async(Dispatchers.Default) { log.i { "hanging" } }
        entered.await()
        assertTrue(returns { repeat(1_000) { log.i { "while hanging" } } }, "each call waits anew")
        release.open()
        hanging.await()
        log.i { "after" }
        val _ = logger.awaitFlushed()

        val received = sink.received
        assertEquals(listOf<Any?>(FIELDS_SKIPPED), received.take(1_000).map { it.fields["fields"] }.distinct())
        assertEquals(listOf<Any?>("ada", "ada"), received.drop(1_000).map { it.fields["user"] })
        assertEquals(1, reports.size, "$reports")
    }
}
