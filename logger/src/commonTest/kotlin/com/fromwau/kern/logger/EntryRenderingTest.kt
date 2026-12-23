package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.text.InternalKernApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest

/** Whatever one entry holds, a sink that renders it writes it and those behind it. */
@OptIn(InternalKernApi::class)
class EntryRenderingTest {
    private val reports = mutableListOf<String>()
    private val logger = testLogger(reports)
    private val log = logger.tag("app")

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    /** The lines a sink writes in [format] for what [block] logs and for one more entry, as the built-in sinks do. */
    private suspend fun linesOf(format: LogFormat, block: () -> Unit): List<String> {
        val lines = mutableListOf<String>()
        val render = lineRenderer(format)
        val sink = LogSink("lines") { entry, config ->
            lines += render(entry, config.timestamp)
            Ok(Unit)
        }
        val installed = logger.addOrFail(sink)
        block()
        log.i { "behind" }
        val _ = logger.awaitFlushed()
        assertEquals(0, installed.health.value.dropped)
        logger.removeOrFail(sink)
        assertContains(lines.last(), "behind")
        return lines.dropLast(1)
    }

    /** What a Java map with a null key looks like from Kotlin. */
    @Suppress("UNCHECKED_CAST")
    private fun withNullKey(vararg others: Pair<String, Any?>): Map<String, Any?> =
        mapOf<String?, Any?>(null to "v", *others) as Map<String, Any?>

    @Test
    fun `a null key is written as null in the fields of a call and of a fields block`() = runTest {
        val calls: List<() -> Unit> = listOf(
            { logger.log("app", LogLevel.INFO, fields = withNullKey()) { "entry" } },
            { logger.log("app", LogLevel.INFO, fields = withNullKey("a" to 1)) { "entry" } },
            { log.fields { withNullKey("a" to 1) }.i { "entry" } },
        )
        calls.forEach { call ->
            assertContains(linesOf(LogFormat.TEXT, call).single(), " null=v")
            assertContains(linesOf(LogFormat.JSON, call).single(), "\"null\":\"v\"")
        }
        assertEquals(emptyList(), reports)
    }

    @Test
    fun `an entry of any time is written with its time`() = runTest {
        val times = listOf(
            Instant.DISTANT_PAST,
            Instant.DISTANT_FUTURE,
            Instant.fromEpochMilliseconds(Long.MIN_VALUE),
            Instant.fromEpochMilliseconds(Long.MAX_VALUE),
            Instant.fromEpochSeconds(Long.MIN_VALUE),
            Instant.fromEpochSeconds(Long.MAX_VALUE),
        )
        listOf(LogFormat.TEXT, LogFormat.JSON).forEach { format ->
            val lines = linesOf(format) {
                times.forEach { logger.log("app", LogLevel.INFO, fields = mapOf("a" to 1), at = it) { "far" } }
            }
            assertEquals(times.size, lines.size, "$lines")
            lines.forEach { assertTrue("far" in it && ("a=1" in it || "\"a\":1" in it), it) }
        }
        assertEquals(emptyList(), reports)
    }

    @Test
    fun `an entry that cannot be rendered is written with its message and reported`() = runTest {
        val broken = object : AbstractMap<String, Any?>() {
            override val entries: Set<Map.Entry<String, Any?>> get() = error("broken")
        }
        val entry = LogEntry(Instant.fromEpochSeconds(0), "app", LogLevel.INFO, "order\npaid", broken)

        val lines = mapOf(
            LogFormat.TEXT to
                "1970-01-01T00:00:00Z INFO app - order\\npaid <the rest of the entry threw IllegalStateException>",
            LogFormat.JSON to
                """{"timestamp":"1970-01-01T00:00:00.000000000Z","tag":"app","level":"INFO","message":"order\npaid",""" +
                """"error":"<the rest of the entry threw IllegalStateException>"}""",
        )
        lines.forEach { (val format = key, val expected = value) ->
            var line = ""
            val printed = mutableListOf<String>()
            withRenderingReportsTo({ printed += it }) { line = lineRenderer(format)(entry, Timestamp.On) }

            assertEquals(expected, line)
            assertTrue(printed.any { "could not render the entry" in it && "broken" in it }, "$printed")
        }
        withRenderingReportsTo({}) {
            val reduced = "order\npaid <the rest of the entry threw IllegalStateException>"
            assertEquals(reduced, entry.body())
            assertEquals(reduced, entry.summary())
        }
    }

    @Test
    fun `a format of the app's own around JSON gets the reduced object too`() {
        val broken = object : AbstractMap<String, Any?>() {
            override val entries: Set<Map.Entry<String, Any?>> get() = error("broken")
        }
        val entry = LogEntry(Instant.fromEpochSeconds(0), "app", LogLevel.INFO, "order", broken)
        val framed = LogFormat { "<14>${LogFormat.JSON.render(it)}" }

        val line = withRenderingReportsTo({}) { lineRenderer(framed)(entry, Timestamp.On) }

        assertTrue(line.startsWith("<14>{") && line.endsWith("}"), line)
    }

    @Test
    fun `a throw of a class without a name is not called null`() = runTest {
        val unnamed = object : RuntimeException("broken") {}
        val value = object {
            override fun toString(): String = throw unnamed
        }

        listOf(LogFormat.TEXT, LogFormat.JSON).forEach { format ->
            val line = linesOf(format) { log.i("value" to value) { "entry" } }.single()

            assertContains(line, "<toString() threw an unnamed error>")
        }
    }
}
