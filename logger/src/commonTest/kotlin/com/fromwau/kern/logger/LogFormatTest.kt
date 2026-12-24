package com.fromwau.kern.logger

import com.fromwau.kern.logger.test.TestSink
import com.fromwau.kern.result.Ok
import com.fromwau.kern.terminal.escapeControls
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest

class LogFormatTest {
    private val reports = mutableListOf<String>()
    private val logger = testLogger(reports)

    private val entry = LogEntry(
        timestamp = Instant.parse("2026-08-11T12:34:56.789Z"),
        tag = "Scanner",
        level = LogLevel.INFO,
        message = "scan complete",
        fields = mapOf("count" to 412),
    )

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    @Test
    fun `render gives the line a built-in sink writes`() {
        assertEquals(entry.toTextLine(systemLocalClock()), LogFormat.TEXT.render(entry).toString())
        assertEquals(entry.toJsonLine(), LogFormat.JSON.render(entry))
    }

    @Test
    fun `a format of your own renders the line and may build on a built-in one`() {
        val short = LogFormat { entry -> "${entry.level}: ${entry.message.escapeControls()}" }
        val framed = LogFormat { entry -> "<14>${LogFormat.JSON.render(entry)}" }

        assertEquals("INFO: one\\ntwo", lineRenderer(short)(entry.copy(message = "one\ntwo"), Timestamp.On))
        assertEquals("<14>${entry.toJsonLine()}", lineRenderer(framed)(entry, Timestamp.On))
    }

    @Test
    fun `the built-in formats print as their names`() {
        assertEquals("[TEXT, JSON]", listOf(LogFormat.TEXT, LogFormat.JSON).toString())
    }

    @Test
    fun `a format that throws writes text lines and is reported once naming the sink`() = runTest {
        val thrown = IllegalStateException("no such column")
        val lines = mutableListOf<String>()
        val other = TestSink("other")
        val render = lineRenderer { entry -> if (entry.message == "fine") "own" else throw thrown }
        val _ = logger.addOrFail(other)
        val _ = logger.addOrFail(
            LogSink("columns") { entry, config ->
                lines += render(entry, config.timestamp)
                Ok(Unit)
            },
            SinkConfig(level = LogLevel.INFO, timestamp = Timestamp.Off),
        )

        listOf("first", "fine", "second").forEach { logger.tag("app").i("n" to 1) { it } }
        logger.awaitFlushedWithReports()

        assertEquals(listOf("INFO    app - first n=1", "own", "INFO    app - second n=1"), lines)
        val report = other.received.single { it.tag == INTERNAL_TAG }
        assertContains(report.message, "sink \"columns\" could not render the entry: its LogFormat threw")
        assertSame(thrown, report.throwable)
        assertContains(reports.single(), thrown.stackTraceToString())
    }
}
