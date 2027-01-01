package com.fromwau.kern.crash.screen

import com.fromwau.kern.dirs.AppId
import com.fromwau.kern.logger.LogEntry
import com.fromwau.kern.logger.LogLevel
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.result.assertSuccess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

class CrashReportTest {
    @Test
    fun `the report names the type and message and carries the whole trace and the log lines`() {
        val thrown = IllegalArgumentException("no width")

        val report = app(recentLog = logOf("up", "slow")).reportOf(thrown)

        assertEquals("echo", report.app)
        assertEquals("IllegalArgumentException", report.type.substringAfterLast('.'))
        assertEquals("no width", report.message)
        assertEquals(thrown.stackTraceToString(), report.trace)
        assertEquals(listOf("INFO app: up", "INFO app: slow"), report.recentLog)
    }

    @Test
    fun `the text holds the type and message then the frame then the trace then the log lines`() {
        val report = CrashReport(
            app = "echo",
            type = "IllegalStateException",
            message = "no track selected",
            where = "com.fromwau.echo.Queue.next(Queue.kt:42)",
            trace = "the trace\n",
            recentLog = listOf("INFO bar: up", "WARN bar: slow"),
        )

        val expected = """
            |echo stopped: IllegalStateException: no track selected
            |at com.fromwau.echo.Queue.next(Queue.kt:42)
            |
            |the trace
            |
            |The last log lines:
            |INFO bar: up
            |WARN bar: slow
            |
        """.trimMargin()
        assertEquals(expected, report.text())
        assertEquals(expected, report.copy(trace = "the trace").text())
    }

    @Test
    fun `the text leaves out what the report does not have`() {
        val report = CrashReport(
            app = "echo",
            type = "Error",
            message = null,
            where = null,
            trace = "the trace",
            recentLog = emptyList(),
        )

        assertEquals("echo stopped: Error\n\nthe trace\n", report.text())
    }

    @Test
    fun `a report whose message throws says so`() {
        val report = app().reportOf(HostileException())

        assertEquals("HostileException", report.type.substringAfterLast('.'))
        val message = report.message.orEmpty()
        assertTrue(message.startsWith("<the message threw ") && "IllegalStateException" in message, message)
        assertTrue(message in report.text(), report.text())
    }

    @Test
    fun `a trace over the limit keeps its start and end`() {
        // Four bytes each, so a cut by bytes alone would fall inside one.
        val long = "\uD83D\uDE00".repeat(100_000)

        val trace = app().reportOf(type = "Error", message = null, where = null, trace = "x first\n$long\nlast").trace

        val bytes = trace.encodeToByteArray()
        assertTrue(bytes.size <= 262_144, "${bytes.size} bytes")
        assertTrue(bytes.size > 260_000, "${bytes.size} bytes")
        assertTrue(trace.startsWith("x first\n"), trace.take(20))
        assertTrue(trace.endsWith("\nlast"), trace.takeLast(20))
        assertTrue("bytes of the trace cut here" in trace, "no word of the cut")
        assertEquals(trace, bytes.decodeToString())
    }

    @Test
    fun `a trace at the limit stays whole`() {
        val trace = "x".repeat(262_144)

        assertEquals(trace, app().reportOf(type = "Error", message = null, where = null, trace = trace).trace)
    }

    @Test
    fun `showLog false leaves the lines out`() {
        val report = app(recentLog = logOf("up"), showLog = false).reportOf(IllegalStateException("boom"))

        assertEquals(emptyList(), report.recentLog)
    }

    private fun app(
        recentLog: RecentLog? = null,
        showLog: Boolean = true,
    ) = CrashApp(
        id = AppId("com", "fromwau", "echo"),
        ownPackage = "com.fromwau.echo",
        recentLog = recentLog,
        showLog = showLog,
    )

    private fun logOf(vararg messages: String): RecentLog {
        val recent = RecentLog()
        for (message in messages) {
            val entry = LogEntry(Instant.fromEpochSeconds(0), "app", LogLevel.INFO, message)
            recent.write(entry, SinkConfig()).assertSuccess()
        }
        return recent
    }
}

/** An exception whose every description throws, as a broken `toString()` override does. */
internal class HostileException : Exception() {
    override val message: String
        get() = throw IllegalStateException("message")

    override fun toString(): String = throw IllegalStateException("toString")
}
