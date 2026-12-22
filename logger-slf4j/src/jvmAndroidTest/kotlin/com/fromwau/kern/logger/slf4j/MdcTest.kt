package com.fromwau.kern.logger.slf4j

import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.slf4j.LoggerFactory
import org.slf4j.MDC

class MdcTest {
    @AfterTest
    fun cleanup() = MDC.clear()

    private fun <T> onNewThread(block: () -> T): T {
        var result: Result<T>? = null
        thread { result = runCatching(block) }.join()
        return result!!.getOrThrow()
    }

    @Test
    fun `a value is there until it is removed or closed`() {
        MDC.put("a", "1")
        MDC.putCloseable("b", "2").use { assertEquals("2", MDC.get("b")) }
        assertNull(MDC.get("b"))
        assertEquals("1", MDC.get("a"))

        MDC.remove("a")
        MDC.remove("never put")
        assertNull(MDC.get("a"))
    }

    @Test
    fun `the copy of the context map belongs to the caller`() {
        MDC.put("a", "1")

        val copy = MDC.getCopyOfContextMap()
        copy["a"] = "changed"
        copy["b"] = "2"

        assertEquals(mapOf("a" to "1"), MDC.getCopyOfContextMap())
    }

    @Test
    fun `the copy is null when nothing is set`() {
        assertNull(MDC.getCopyOfContextMap())

        MDC.put("a", "1")
        MDC.remove("a")
        assertNull(MDC.getCopyOfContextMap())
    }

    @Test
    fun `setting a context map replaces the old one and copies the new one`() {
        MDC.put("old", "1")
        val map = mutableMapOf("new" to "2")

        MDC.setContextMap(map)
        map["later"] = "3"
        assertEquals(mapOf("new" to "2"), MDC.getCopyOfContextMap())

        MDC.setContextMap(null)
        assertNull(MDC.getCopyOfContextMap())
    }

    @Test
    fun `a null key in a context map is the field null and costs no other entry`() {
        val sink = onlySink()
        val log = LoggerFactory.getLogger("app.Service")

        MDC.setContextMap(HashMap<String?, String?>().apply { put(null, "v") })
        log.info("odd")
        MDC.clear()
        log.info("behind")

        assertEquals(
            listOf("odd" to mapOf<String, Any?>("null" to "v"), "behind" to emptyMap()),
            sink.written().map { it.message to it.fields },
        )
        removeSinks()
    }

    @Test
    fun `a new thread starts empty`() {
        MDC.put("a", "1")
        MDC.pushByKey("s", "1")

        assertNull(onNewThread { MDC.getCopyOfContextMap() })
        assertNull(onNewThread { MDC.getMDCAdapter().getCopyOfDequeByKey("s") })
    }

    @Test
    fun `a map handed to another thread is in its entries and clearing it there leaves the one here`() {
        val sink = onlySink()
        val log = LoggerFactory.getLogger("app.Service")
        MDC.put("request", "r1")
        val handed = MDC.getCopyOfContextMap()

        onNewThread {
            MDC.setContextMap(handed)
            log.info("there")
            MDC.clear()
            log.info("cleared")
        }
        log.info("here")

        assertEquals(
            mapOf("there" to mapOf("request" to "r1"), "cleared" to emptyMap(), "here" to mapOf("request" to "r1")),
            sink.written().associate { it.message to it.fields },
        )
        removeSinks()
    }

    @Test
    fun `values pushed by key pop in reverse order and then give null`() {
        MDC.pushByKey("s", "1")
        MDC.pushByKey("s", null)
        MDC.pushByKey("s", "3")
        assertEquals(listOf("3", null, "1"), MDC.getMDCAdapter().getCopyOfDequeByKey("s").toList())

        assertEquals(listOf("3", null, "1", null), List(4) { MDC.popByKey("s") })
        assertNull(MDC.getMDCAdapter().getCopyOfDequeByKey("s"))
        assertNull(MDC.popByKey("never pushed"))
    }

    @Test
    fun `the copy of a deque belongs to the caller`() {
        MDC.pushByKey("s", "1")

        MDC.getMDCAdapter().getCopyOfDequeByKey("s").push("2")

        assertEquals(listOf("1"), MDC.getMDCAdapter().getCopyOfDequeByKey("s").toList())
    }

    @Test
    fun `clearing one deque leaves the others and clearing the MDC empties all`() {
        MDC.pushByKey("s", "1")
        MDC.pushByKey("t", "1")

        MDC.getMDCAdapter().clearDequeByKey("s")
        assertNull(MDC.getMDCAdapter().getCopyOfDequeByKey("s"))
        assertEquals(listOf("1"), MDC.getMDCAdapter().getCopyOfDequeByKey("t").toList())

        MDC.clear()
        assertNull(MDC.getMDCAdapter().getCopyOfDequeByKey("t"))
    }

    @Test
    fun `a null key for a deque does nothing`() {
        MDC.pushByKey(null, "1")
        MDC.getMDCAdapter().clearDequeByKey(null)

        assertNull(MDC.popByKey(null))
        assertNull(MDC.getMDCAdapter().getCopyOfDequeByKey(null))
    }
}
