package com.fromwau.kern.logger.slf4j

import com.fromwau.kern.logger.ConfiguredSink
import com.fromwau.kern.logger.Log
import com.fromwau.kern.logger.LogSink
import com.fromwau.kern.logger.LoggerConfig
import com.fromwau.kern.logger.test.TestSink
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.slf4j.event.Level
import org.slf4j.event.SubstituteLoggingEvent
import org.slf4j.helpers.SubstituteLogger

class SinksAndThreadsTest {
    private val log = LoggerFactory.getLogger("app.Service")

    @AfterTest
    fun cleanup() = removeSinks()

    @Test
    fun `what a sink logs through SLF4J while it writes reaches the other sinks and never itself`() {
        val writes = AtomicInteger()
        val client = LoggerFactory.getLogger("http.Client")
        val sending = LogSink("sending") { entry, _ ->
            writes.incrementAndGet()
            client.info("sent {}", entry.message)
            Ok(Unit)
        }
        val other = TestSink()
        // First, so it has the order before the sending sink can write it and log its own line.
        Log.configure { LoggerConfig(listOf(ConfiguredSink(other), ConfiguredSink(sending))) }.assertSuccess()

        log.info("order")

        // The second flush waits for what the first one's writes logged.
        Log.flush().assertSuccess()
        assertEquals(listOf("order", "sent order"), other.written().map { it.message })
        assertEquals(1, writes.get())
    }

    @Test
    fun `an entry SLF4J kept while it started arrives through its stand-in for the logger`() {
        val sink = onlySink()
        val standIn = SubstituteLogger("app.Service", LinkedBlockingQueue(), false)
        standIn.setDelegate(log)

        // SLF4J looks the method up by its name, and drops the entry without it.
        assertTrue(standIn.isDelegateEventAware)
        standIn.log(
            SubstituteLoggingEvent().apply {
                level = Level.WARN
                message = "early"
            },
        )

        assertEquals(listOf("early"), sink.written().map { it.message })
    }

    @Test
    fun `lines of many threads all arrive with the MDC of their thread`() {
        val sink = onlySink()

        List(16) { id ->
            thread {
                MDC.put("thread", "$id")
                repeat(200) { LoggerFactory.getLogger("t$id").info("{} {}", id, it) }
            }
        }.forEach { it.join() }

        val written = sink.written()
        assertEquals(3_200, written.size)
        repeat(16) { id ->
            val own = written.filter { it.tag == "t$id" }
            assertEquals(List(200) { "$id $it" }, own.map { it.message })
            assertEquals(setOf(mapOf<String, Any?>("thread" to "$id")), own.map { it.fields }.toSet())
        }
    }
}
