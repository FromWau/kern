package com.fromwau.kern.logger.slf4j

import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.slf4j.LoggerFactory
import org.slf4j.MarkerFactory

class MessagesTest {
    private val log = LoggerFactory.getLogger("app.Service")
    private val cause = IOException("disk full")

    @AfterTest
    fun cleanup() = removeSinks()

    @Test
    fun `arguments fill the placeholders`() {
        val sink = onlySink()

        log.info("one {}", 1)
        log.info("two {} {}", 1, 2)
        log.info("three {} {} {}", 1, null, listOf(3))
        log.info("array {}", intArrayOf(1, 2) as Any)
        log.info("escaped \\{} {}", 1)
        log.info("too few {} {}", 1)

        assertEquals(
            listOf("one 1", "two 1 2", "three 1 null [3]", "array [1, 2]", "escaped {} 1", "too few 1 {}"),
            sink.written().map { it.message },
        )
    }

    @Test
    fun `a throwable after the arguments belongs to the entry`() {
        val sink = onlySink()

        log.error("failed", cause)
        log.error("failed {}", "a", cause)
        log.error("failed {} {}", "a", "b", cause)
        log.atError().setCause(cause).log("failed")
        log.atError().log("failed {}", "a", cause)

        val written = sink.written()
        assertEquals(
            listOf("failed", "failed a", "failed a b", "failed", "failed a"),
            written.map { it.message },
        )
        written.forEach { assertSame(cause, it.throwable) }
    }

    @Test
    fun `a throwable as the only argument belongs to the entry`() {
        val sink = onlySink()

        log.error("failed", cause as Any)
        log.error("failed {}", cause as Any)
        log.error(MarkerFactory.getMarker("AUDIT"), "failed", cause as Any)

        val written = sink.written()
        assertEquals(listOf("failed", "failed {}", "failed"), written.map { it.message })
        written.forEach { assertSame(cause, it.throwable) }
    }

    @Test
    fun `a missing message is written as null and keeps its throwable`() {
        val sink = onlySink()

        log.info(null)
        log.error(null, cause)
        log.atWarn().addKeyValue("port", 80).log()

        val written = sink.written()
        assertEquals(listOf("null", "null", "null"), written.map { it.message })
        assertNull(written[0].throwable)
        assertSame(cause, written[1].throwable)
        assertEquals(mapOf<String, Any?>("port" to 80), written[2].ownFields)
    }

    @Test
    fun `an argument whose toString throws costs only its own text`() {
        val sink = onlySink()
        val broken = object {
            override fun toString(): String = error("broken")
        }

        val printed = printedToStderr { log.info("user {} on port {}", broken, 80) }

        assertEquals(listOf("user [FAILED toString()] on port 80"), sink.written().map { it.message })
        assertTrue("broken" in printed)
    }

    @Test
    fun `an argument is read when it is logged`() {
        val sink = onlySink()
        val items = mutableListOf("a")

        log.info("items {}", items)
        items += "b"

        assertEquals("items [a]", sink.written().single().message)
    }

    @Test
    fun `the fluent API takes suppliers`() {
        val sink = onlySink()

        log.atInfo().setMessage { "port {}" }.addArgument { 80 }.addKeyValue("tls") { true }.log()

        val entry = sink.written().single()
        assertEquals("port 80", entry.message)
        assertEquals(mapOf<String, Any?>("tls" to true), entry.ownFields)
    }
}
