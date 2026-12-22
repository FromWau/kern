package com.fromwau.kern.logger.slf4j

import com.fromwau.kern.logger.LogEntry
import com.fromwau.kern.logger.LogLevel
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.slf4j.Marker
import org.slf4j.MarkerFactory
import org.slf4j.event.Level
import org.slf4j.event.SubstituteLoggingEvent
import org.slf4j.helpers.BasicMDCAdapter
import org.slf4j.spi.LoggingEventAware
import org.slf4j.spi.MDCAdapter

class FieldsTest {
    private val log = LoggerFactory.getLogger("app.Service")
    private val audit = MarkerFactory.getMarker("AUDIT")
    private val security = MarkerFactory.getMarker("SECURITY")

    @AfterTest
    fun cleanup() {
        MDC.clear()
        removeSinks()
    }

    private fun fieldsOf(block: () -> Unit): Map<String, Any?> {
        val sink = onlySink()
        block()
        return sink.written().single().fields
    }

    @Test
    fun `key value pairs keep their types and the last of a key wins`() {
        val fields = fieldsOf {
            log.atInfo().addKeyValue("port", 80).addKeyValue("tls", true).addKeyValue("port", 443)
                .addKeyValue("user", null as Any?).addKeyValue(null, "no key").log("up")
        }

        assertEquals(mapOf("port" to 443, "tls" to true, "user" to null, "null" to "no key"), fields)
    }

    @Test
    fun `the MDC is in every entry of its thread`() {
        val fields = fieldsOf {
            MDC.put("request", "r1")
            MDC.put("user", null)
            log.info("paid")
        }

        assertEquals(mapOf<String, Any?>("request" to "r1", "user" to null), fields)
    }

    @Test
    fun `an entry keeps the MDC of its call`() {
        val fields = fieldsOf {
            MDC.put("request", "r1")
            log.info("paid")
            MDC.put("request", "r2")
        }

        assertEquals(mapOf<String, Any?>("request" to "r1"), fields)
    }

    @Test
    fun `an entry SLF4J kept while it started has its own time and not the MDC of the thread that replays it`() {
        val sink = onlySink()
        val kept = SubstituteLoggingEvent().apply {
            level = Level.WARN
            message = "early {}"
            argumentArray = arrayOf(1)
            timeStamp = 1_000
            addMarker(audit)
        }
        MDC.put("request", "of another thread")

        (log as LoggingEventAware).log(kept)

        assertEquals(
            LogEntry(
                timestamp = Instant.fromEpochMilliseconds(1_000),
                tag = "app.Service",
                level = LogLevel.WARN,
                message = "early 1",
                fields = mapOf("marker" to "AUDIT"),
            ),
            sink.written().single(),
        )
    }

    @Test
    fun `values pushed by key are a list with the last pushed first`() {
        val fields = fieldsOf {
            MDC.pushByKey("step", "outer")
            MDC.pushByKey("step", "inner")
            log.info("working")
        }

        assertEquals(mapOf<String, Any?>("step" to listOf("inner", "outer")), fields)
    }

    @Test
    fun `one marker is its name and several are a list`() {
        assertEquals(mapOf<String, Any?>("marker" to "AUDIT"), fieldsOf { log.info(audit, "login") })
        assertEquals(mapOf<String, Any?>("marker" to "AUDIT"), fieldsOf { log.info(audit, "login {}", 1) })
        assertEquals(
            mapOf<String, Any?>("marker" to listOf("AUDIT", "SECURITY")),
            fieldsOf { log.atInfo().addMarker(audit).addMarker(null).addMarker(security).log("login") },
        )
    }

    @Test
    fun `a marker names the markers it refers to`() {
        val parent = MarkerFactory.getDetachedMarker("LOGIN").apply { add(audit) }

        assertEquals(mapOf<String, Any?>("marker" to "LOGIN [ AUDIT ]"), fieldsOf { log.info(parent, "login") })
    }

    @Test
    fun `on one key a pair wins over the marker and that over the MDC`() {
        MDC.pushByKey("a", "stack")
        MDC.put("a", "mdc")
        MDC.put("b", "mdc")
        MDC.put("marker", "mdc")

        val fields = fieldsOf { log.atInfo().addMarker(audit).addKeyValue("b", "pair").log("x") }
        assertEquals(mapOf<String, Any?>("a" to "mdc", "b" to "pair", "marker" to "AUDIT"), fields)

        assertEquals(
            "pair",
            fieldsOf { log.atInfo().addMarker(audit).addKeyValue("marker", "pair").log("x") }["marker"],
        )
    }

    @Test
    fun `a marker that throws costs the entry its fields and no more`() {
        val broken = object : Marker by audit {
            override fun toString(): String = error("broken")
        }
        val sink = onlySink()

        val reports = reportsOf { log.info(broken, "login") }

        val entry = sink.written().single { it.tag == "app.Service" }
        assertEquals("login", entry.message)
        assertEquals(mapOf<String, Any?>("fields" to "<fields threw IllegalStateException>"), entry.fields)
        assertTrue("IllegalStateException: broken" in reports.single())
    }

    @Test
    fun `fields come from the adapter the MDC uses`() {
        val adapter = MDC::class.java.getDeclaredField("MDC_ADAPTER").apply { isAccessible = true }
        val own = adapter.get(null) as MDCAdapter
        try {
            // SLF4J keeps its temporary adapter when another thread asks for the MDC while the first starts SLF4J.
            adapter.set(null, BasicMDCAdapter())
            MDC.put("request", "r1")

            assertEquals(mapOf<String, Any?>("request" to "r1"), fieldsOf { log.info("paid") })
        } finally {
            adapter.set(null, own)
        }
    }
}
