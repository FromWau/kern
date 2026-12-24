@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.logger.test.TestSink
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.time.Duration.Companion.ZERO
import kotlinx.coroutines.test.runTest

class BoundFieldsTest {
    private val reports = mutableListOf<String>()
    private val logger = testLogger(reports)
    private val sink = TestSink()

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    @Test
    fun `a logger with fields adds them to every entry before the ones of the call`() = runTest {
        val _ = logger.addOrFail(sink)
        val log = logger.tag("Checkout").fields { "request" to "r1" }
        val failed: Result<Unit, Refused> = Err(Refused)

        log.i { "started" }
        log.w(Refused, "attempt" to 2) { "retrying" }
        log.e(IllegalStateException("boom"), "attempt" to 3) { "gave up" }
        failed.logError(log) { "not paid" }
        val _ = logger.awaitFlushed()

        assertEquals(
            listOf(
                listOf("request" to "r1"),
                listOf("request" to "r1", "attempt" to 2),
                listOf("request" to "r1", "attempt" to 3),
                listOf("request" to "r1"),
            ),
            sink.received.map { it.fields.toList() },
        )
    }

    /** The fields of the one entry [log] logs, passing [own] with it. */
    private suspend fun fieldsOf(
        log: TaggedLogger,
        vararg own: Pair<String, Any?>,
    ): List<Pair<String, Any?>> {
        log.i(*own) { "entry" }
        val _ = logger.awaitFlushed()
        return sink.received.last { it.message == "entry" }.fields.toList()
    }

    @Test
    fun `fixed fields are on every entry before the ones of the call`() = runTest {
        val _ = logger.addOrFail(sink)
        val log = logger.tag("Worker").fields("job" to 7, "worker" to null)

        assertEquals(listOf("job" to 7, "worker" to null), fieldsOf(log))
        assertEquals(listOf("job" to 7, "worker" to 1, "step" to 2), fieldsOf(log, "worker" to 1, "step" to 2))
    }

    @Test
    fun `fixed fields are stored once and every entry without others has that one map`() = runTest {
        val _ = logger.addOrFail(sink)
        val log = logger.tag("Worker").fields("job" to 7).fields().fields("worker" to 1)

        repeat(2) { log.i { "entry" } }
        val _ = logger.awaitFlushed()

        assertEquals(mapOf<String, Any?>("job" to 7, "worker" to 1), sink.received.first().fields)
        assertSame(sink.received.first().fields, sink.received.last().fields)
    }

    @Test
    fun `a sink cannot change the fixed fields of the entries after it`() = runTest {
        val _ = logger.addOrFail(sink)
        val _ = fieldsOf(logger.tag("Worker").fields("job" to 7))

        @Suppress("UNCHECKED_CAST")
        val fields = sink.received.single().fields as MutableMap<String, Any?>
        assertFailsWith<UnsupportedOperationException> { fields["job"] = 8 }
    }

    @Test
    fun `fixed fields and blocks add up in any order and the later call wins`() = runTest {
        val _ = logger.addOrFail(sink)
        val app = logger.tag("app")

        assertEquals(
            listOf("a" to "block", "b" to "fixed", "c" to "block"),
            fieldsOf(app.fields("a" to "fixed", "b" to "fixed").fields {
                "a" to "block"
                "c" to "block"
            }),
        )
        assertEquals(
            listOf("a" to "fixed", "b" to "block", "c" to "last", "d" to "call"),
            fieldsOf(
                app.fields {
                    "a" to "block"
                    "b" to "block"
                    "c" to "block"
                }.fields("a" to "fixed", "c" to "fixed", "d" to "fixed").fields { "c" to "last" },
                "d" to "call",
            ),
        )
    }

    @Test
    fun `a key added twice in one call keeps its first place and its last value`() = runTest {
        val _ = logger.addOrFail(sink)
        val expected = listOf<Pair<String, Any?>>("a" to 3, "b" to 2)

        assertEquals(expected, fieldsOf(logger.tag("app").fields("a" to 1, "b" to 2, "a" to 3)))
        assertEquals(
            expected,
            fieldsOf(
                logger.tag("app").fields {
                    "a" to 1
                    putAll(mapOf(Pair("a", 2), Pair("b", 2)))
                    "a" to 3
                },
            ),
        )
    }

    @Test
    fun `an empty fields call adds nothing and keeps the fields before it`() = runTest {
        val _ = logger.addOrFail(sink)
        val app = logger.tag("app")

        assertEquals(emptyList(), fieldsOf(app.fields()))
        assertEquals(emptyList(), fieldsOf(app.fields { }))
        assertEquals(emptyList(), fieldsOf(app.fields { putAll(emptyMap()) }))
        assertEquals(listOf<Pair<String, Any?>>("job" to 7), fieldsOf(app.fields("job" to 7).fields().fields { }))
    }

    @Test
    fun `a block that throws halfway adds none of its fields and hides none before it`() = runTest {
        val _ = logger.addOrFail(sink)
        val log = logger.tag("app").fields("user" to "nobody").fields {
            "user" to "ada"
            putAll(mapOf(Pair("cart", 3)))
            error("no request")
        }

        assertEquals(
            listOf("user" to "nobody", "fields" to "<fields threw IllegalStateException>", "order" to 7),
            fieldsOf(log, "order" to 7),
        )
    }

    @Test
    fun `a scope kept after its block ended changes no entry`() = runTest {
        val _ = logger.addOrFail(sink)
        lateinit var kept: FieldsScope
        val log = logger.tag("app").fields {
            kept = this
            "user" to "ada"
        }

        logger.holdUntilConfigured()
        log.i { "entry" }
        kept.putAll(mapOf("late" to true))
        val _ = logger.awaitFlushed()

        assertEquals(mapOf<String, Any?>("user" to "ada"), sink.received.single().fields)
    }

    @Test
    fun `the logger that fields was called on stays without them`() = runTest {
        val _ = logger.addOrFail(sink)
        val log = logger.tag("Checkout")
        val _ = log.fields { "request" to "r1" }

        log.i { "plain" }
        val _ = logger.awaitFlushed()

        assertEquals(emptyMap(), sink.received.single().fields)
    }

    @Test
    fun `nested fields add up and the inner one wins and the call wins over both`() = runTest {
        val _ = logger.addOrFail(sink)
        val log = logger.tag("Checkout")
            .fields { putAll(mapOf(Pair("a", "outer"), Pair("b", "outer"), Pair("c", "outer"))) }
            .fields { putAll(mapOf(Pair("b", "inner"), Pair("c", "inner"))) }

        log.i("c" to "call") { "paid" }
        val _ = logger.awaitFlushed()

        assertEquals(mapOf<String, Any?>("a" to "outer", "b" to "inner", "c" to "call"), sink.received.single().fields)
    }

    @Test
    fun `the block runs once per entry however many sinks take it and not at all when none does`() = runTest {
        val second = TestSink("second")
        val _ = logger.addOrFail(sink, SinkConfig(LogLevel.INFO))
        val _ = logger.addOrFail(second, SinkConfig(LogLevel.INFO))
        var runs = 0
        val log = logger.tag("Checkout").fields { "run" to ++runs }

        log.d { "filtered" }
        log.i { "first" }
        log.i { "second" }
        val _ = logger.awaitFlushed()

        assertEquals(2, runs)
        assertEquals(listOf<Any?>(1, 2), sink.received.map { it.fields["run"] })
        assertEquals(listOf<Any?>(1, 2), second.received.map { it.fields["run"] })
    }

    @Test
    fun `a held entry takes its fields when it is logged`() = runTest {
        val _ = logger.addOrFail(sink)
        var request = "r1"
        val log = logger.tag("Checkout").fields { "request" to request }

        logger.holdUntilConfigured()
        log.i { "held" }
        request = "r2"
        val _ = logger.awaitFlushed()

        assertEquals("r1", sink.received.single().fields["request"])
    }

    @Test
    fun `an entry keeps its fields when the map its block added changes later`() = runTest {
        val _ = logger.addOrFail(sink)
        val context = mutableMapOf<String, Any?>()
        val log = logger.tag("Checkout").fields { putAll(context.also { it["step"] = it.size }) }

        logger.holdUntilConfigured()
        log.i { "first" }
        context["added"] = "later"
        val _ = logger.awaitFlushed()

        assertEquals(mapOf<String, Any?>("step" to 0), sink.received.single().fields)
    }

    @Test
    fun `a block that throws is reported and the entry keeps its message and every other field`() = runTest {
        val _ = logger.addOrFail(sink)
        val thrown = IllegalStateException("no request")
        val log = logger.tag("Checkout")
            .fields { "host" to "a" }
            .fields { throw thrown }

        log.i("order" to 7) { "paid" }
        val _ = logger.awaitFlushed()

        val entry = sink.received.single { it.tag == "Checkout" }
        assertEquals("paid", entry.message)
        assertEquals(
            mapOf<String, Any?>("host" to "a", "fields" to "<fields threw IllegalStateException>", "order" to 7),
            entry.fields,
        )
        val report = sink.received.single { it.tag == INTERNAL_TAG }
        assertContains(report.message, "the fields of an entry tagged \"Checkout\" threw")
        assertSame(thrown, report.throwable)
        assertContains(reports.single(), thrown.stackTraceToString())
    }

    @Test
    fun `a map that throws while it is read is reported and the entry still logged`() = runTest {
        val _ = logger.addOrFail(sink)
        val broken = unreadableFields { throw IllegalStateException("changed meanwhile") }

        logger.tag("Checkout").fields { putAll(broken) }.i("order" to 7) { "paid" }
        val _ = logger.awaitFlushed()

        assertEquals(7, sink.received.single { it.tag == "Checkout" }.fields["order"])
        assertContains(reports.single(), "the fields of an entry tagged \"Checkout\" threw")
    }

    @Test
    fun `an entry a fields block logs through its own logger says that its fields were skipped`() = runTest {
        val _ = logger.addOrFail(sink)
        lateinit var log: TaggedLogger
        log = logger.tag("Checkout").fields { "host" to "a" }.fields {
            log.d(Pair("cached", true)) { "reading the request" }
            "request" to "r1"
        }

        log.i { "first" }
        log.i { "second" }
        val _ = logger.awaitFlushed()

        val inside = mapOf<String, Any?>("host" to "a", "fields" to FIELDS_SKIPPED, "cached" to true)
        val outside = mapOf<String, Any?>("host" to "a", "request" to "r1")
        assertEquals(
            listOf(
                "reading the request" to inside,
                "first" to outside,
                "reading the request" to inside,
                "second" to outside,
            ),
            sink.received.map { it.message to it.fields },
        )
        assertEquals(emptyList(), reports)
    }

    @Test
    fun `an entry a fields block logs through another logger has the fields of that one`() = runTest {
        val _ = logger.addOrFail(sink)
        lateinit var checkout: TaggedLogger
        val session = logger.tag("Session").fields {
            checkout.d { "from the session" }
            "session" to "s1"
        }
        checkout = logger.tag("Checkout").fields {
            session.d { "from the checkout" }
            "request" to "r1"
        }

        checkout.i { "paid" }
        val _ = logger.awaitFlushed()

        assertEquals(
            listOf<Pair<String, Map<String, Any?>>>(
                "from the session" to mapOf("fields" to FIELDS_SKIPPED),
                "from the checkout" to mapOf("session" to "s1"),
                "paid" to mapOf("request" to "r1"),
            ),
            sink.received.map { it.message to it.fields },
        )
    }

    @Test
    fun `a fields block that logs through a new logger with itself ends`() = runTest {
        val _ = logger.addOrFail(sink)
        var runs = 0
        fun logWithNew(message: String) {
            logger.tag("app").fields {
                if (++runs < 100) logWithNew("nested")
                "run" to true
            }.i { message }
        }

        logWithNew("start")
        val _ = logger.awaitFlushed()

        assertEquals(4, runs)
        assertEquals("start", sink.messages.last())
        assertEquals(mapOf<String, Any?>("fields" to FIELDS_SKIPPED), sink.received.first().fields)
    }

    @Test
    fun `a block that keeps throwing is reported once for each kind of throw and marks every entry`() = runTest {
        val _ = logger.addOrFail(sink)
        var runs = 0
        val log = logger.tag("app").fields {
            if (runs++ % 2 == 0) error("no request") else throw NoSuchElementException("no user")
        }
        val derived = log.fields { }

        repeat(50) {
            log.i { "entry" }
            derived.i { "entry" }
        }
        val _ = logger.awaitFlushed()

        val entries = sink.received.filter { it.tag == "app" }
        assertEquals(100, entries.size)
        assertEquals(100, entries.count { "threw" in it.fields["fields"].toString() })
        assertEquals(2, sink.received.count { it.tag == INTERNAL_TAG })
        assertEquals(2, reports.size, "$reports")
    }

    @Test
    fun `a throw whose report failed is reported at the next one of its class and then no more`() {
        val bound = BoundFields(listOf(FieldsBlock { error("no request") }))
        var tries = 0
        fun build() = bound.with(
            emptyMap(),
            FieldsWait(ZERO, onWait = null),
            onThrow = { if (++tries == 1) throw IllegalArgumentException("no room") },
            onSkip = {},
        )

        assertFailsWith<IllegalArgumentException> { build() }
        repeat(3) { val _ = build() }

        assertEquals(2, tries)
    }

    @Test
    fun `a throw while another of its class is being reported adds no report`() {
        lateinit var build: () -> Unit
        val bound = BoundFields(listOf(FieldsBlock { error("no request") }))
        var reports = 0
        build = {
            val _ = bound.with(
                emptyMap(),
                FieldsWait(ZERO, onWait = null),
                onThrow = { if (++reports < 5) build() },
                onSkip = {},
            )
        }

        build()

        assertEquals(1, reports)
    }

    @Test
    fun `a block that threw runs again for the next entry`() = runTest {
        val _ = logger.addOrFail(sink)
        var runs = 0
        val log = logger.tag("Checkout").fields {
            check(++runs > 1) { "not yet" }
            "run" to runs
        }

        log.i { "first" }
        log.i { "second" }
        val _ = logger.awaitFlushed()

        assertEquals(2, sink.received.single { it.message == "second" }.fields["run"])
    }

    @Test
    fun `a run that is over but was left on its thread does not keep the block from running`() {
        val block = FieldsBlock { "host" to "a" }
        fieldsRun = FieldsRun(block, outer = null).also { it.isOver.store(true) }

        val fields = try {
            BoundFields(listOf(block)).with(emptyMap(), FieldsWait(ZERO, onWait = null), onThrow = {}, onSkip = {})
        } finally {
            fieldsRun = null
        }

        assertEquals(mapOf<String, Any?>("host" to "a"), fields)
    }

    private data object Refused : ResultError
}
