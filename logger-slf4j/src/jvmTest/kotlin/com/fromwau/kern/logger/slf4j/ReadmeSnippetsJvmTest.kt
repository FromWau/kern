package com.fromwau.kern.logger.slf4j

import com.fromwau.kern.logger.ConfiguredSink
import com.fromwau.kern.logger.Log
import com.fromwau.kern.logger.LogEntry
import com.fromwau.kern.logger.LogFormat
import com.fromwau.kern.logger.LogLevel
import com.fromwau.kern.logger.LogSink
import com.fromwau.kern.logger.LoggerConfig
import com.fromwau.kern.logger.PlatformSink
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.logger.Timestamp
import com.fromwau.kern.logger.lineRenderer
import com.fromwau.kern.logger.test.TestSink
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.onError
import com.fromwau.kern.text.InternalKernApi
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.slf4j.MarkerFactory

// The README's snippets, kept here so they compile against the real API and do what the README says.
class ReadmeSnippetsJvmTest {
    @AfterTest
    fun cleanup() {
        MDC.clear()
        removeSinks()
    }

    @OptIn(InternalKernApi::class)
    private fun List<LogEntry>.asText(): List<String> {
        val render = lineRenderer(LogFormat.TEXT)
        return map { render(it, Timestamp.Off) }
    }

    @Test
    fun `the quick start prints the line of the library`() {
        val sink = onlySink()

        val log = LoggerFactory.getLogger("com.example.db.Pool")   // in the library
        log.info("{} started with {} connections", "main", 10)

        assertEquals(
            listOf("INFO    com.example.db.Pool - main started with 10 connections"),
            sink.written().asText(),
        )
    }

    @Test
    fun `the call with an MDC value a marker and a pair prints them as fields`() {
        val sink = onlySink()
        val log = LoggerFactory.getLogger("com.example.db.Pool")

        MDC.put("request", "r1")
        log.atWarn().addMarker(MarkerFactory.getMarker("SLOW")).addKeyValue("ms", 1200).log("query took long")

        assertEquals(
            listOf("WARN    com.example.db.Pool - query took long request=r1 marker=SLOW ms=1200"),
            sink.written().asText(),
        )
    }

    @Test
    fun `a thread that puts its name in the MDC has it in what it logs`() {
        val sink = onlySink()
        val log = LoggerFactory.getLogger("com.example.db.Pool")

        thread(name = "worker-1") {
            log.info("before")
            MDC.put("thread", Thread.currentThread().name)
            log.info("after")
        }.join()

        assertEquals(listOf(emptyMap(), mapOf<String, Any?>("thread" to "worker-1")), sink.written().map { it.fields })
    }

    @Test
    fun `the levels per package apply to the loggers of the libraries`() {
        val config = SinkConfig(
            level = LogLevel.INFO,
            tags = mapOf("com.example.db" to LogLevel.DEBUG, "com.example.http" to LogLevel.WARN),
        )
        Log.configure { it.copy(sinks = listOf(ConfiguredSink(PlatformSink(), config))) }
            .onError { error -> Log.tag("App").w(error) { "keeping the old levels" } }

        assertTrue(LoggerFactory.getLogger("com.example.db.Pool").isDebugEnabled)
        assertFalse(LoggerFactory.getLogger("com.example.http.Client").isInfoEnabled)
        assertTrue(LoggerFactory.getLogger("com.example.other.Thing").isInfoEnabled)
    }

    @Test
    fun `a sink that is OFF for its own client gets nothing the client logs on another thread`() {
        val sent = AtomicInteger()
        val clientLog = LoggerFactory.getLogger("com.example.http.Client")
        val uploads = LogSink("uploads") { _, _ ->
            sent.incrementAndGet()
            thread { clientLog.info("posted") }.join()
            Ok(Unit)
        }
        val other = TestSink()
        Log.configure { LoggerConfig(listOf(ConfiguredSink(other))) }.assertSuccess()

        val config = SinkConfig(tags = mapOf("com.example.http" to LogLevel.OFF))
        Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(uploads, config)) }
            .onError { error -> Log.tag("App").w(error) { "not uploading logs" } }
        LoggerFactory.getLogger("com.example.db.Pool").info("started")

        // The second flush waits for what the first one's writes logged.
        Log.flush().assertSuccess()
        assertEquals(listOf("started", "posted"), other.written().map { it.message })
        assertEquals(1, sent.get())
    }
}
