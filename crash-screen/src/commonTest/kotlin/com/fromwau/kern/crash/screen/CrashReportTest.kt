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
    fun `a report at the limit stays whole and one byte more cuts its trace in the middle`() {
        // Around its trace the text of this report takes 22 bytes.
        val whole = "x".repeat(MAX_BYTES - 22)

        val atLimit = app().reportOf(type = "Error", message = null, where = null, trace = whole)
        val over = app().reportOf(type = "Error", message = null, where = null, trace = whole + "x")

        assertEquals(whole, atLimit.trace)
        assertEquals(MAX_BYTES, atLimit.bytes())
        assertEquals("x".repeat(131_029) + "\n... 65 bytes cut here ...\n" + "x".repeat(131_029), over.trace)
    }

    @Test
    fun `a trace over the limit keeps its start and end`() {
        val trace = "first\n${EMOJI.repeat(100_000)}\nlast"

        val report = app().reportOf(type = "Error", message = null, where = null, trace = trace)

        assertTrue(report.bytes() in MAX_BYTES - 100..MAX_BYTES, "${report.bytes()} bytes")
        assertTrue(report.trace.startsWith("first\n$EMOJI"), report.trace.take(20))
        assertTrue(report.trace.endsWith("$EMOJI\nlast"), report.trace.takeLast(20))
    }

    @Test
    fun `a cut trace never holds half a character`() {
        val report = app().reportOf(type = "Error", message = null, where = null, trace = EMOJI.repeat(70_000))

        // 32,757 characters of four bytes are the most that fit in 131,029 bytes.
        val kept = EMOJI.repeat(32_757)
        assertEquals("$kept\n... 17944 bytes cut here ...\n$kept", report.trace)
    }

    @Test
    fun `a cut trace keeps the start of its last cause`() {
        val frames = "\tat x".repeat(30_000)
        val trace = "Error: top\n$frames\nCaused by: Middle\n$frames\nCaused by: Root: why\n$frames"

        val report = app().reportOf(type = "Error", message = "top", where = null, trace = trace)

        assertTrue(report.bytes() <= MAX_BYTES, "${report.bytes()} bytes")
        assertTrue(report.trace.startsWith("Error: top\n\tat x"), report.trace.take(20))
        assertTrue(" bytes cut here ...\nCaused by: Root: why\n\tat x" in report.trace, "no last cause")
    }

    @Test
    fun `a huge message keeps its start and leaves the trace its frames`() {
        // Two bytes each.
        val message = "\u00e9".repeat(200_000)
        val trace = "Error: $message\n\tat first\n\tat last"

        val report = app().reportOf(type = "Error", message = message, where = "first", trace = trace)

        val start = "\u00e9".repeat(8_160) + " ... 383680 bytes cut here ..."
        assertEquals(start, report.message)
        assertEquals("Error: $start\n\tat first\n\tat last", report.trace)
        assertEquals("first", report.where)
    }

    @Test
    fun `huge log lines keep their start and the newest of them stay`() {
        val messages = (10 until 50).map { "$it" + "x".repeat(9_988) }
        val recent = logOf(*messages.toTypedArray())

        val report = app(recentLog = recent).reportOf(type = "Error", message = null, where = null, trace = "trace")

        // Each of the 10,000 bytes "INFO app: 10xxx" has: 4,032 stay, and 16 such lines fit in 64 KiB.
        val newest = (34 until 50).map { "INFO app: $it" + "x".repeat(4_020) + " ... 5968 bytes cut here ..." }
        assertEquals(listOf("... 24 older lines cut here ...") + newest, report.recentLog)
        assertEquals("trace", report.trace)
    }

    @Test
    fun `a report with every part huge stays within the limit and keeps the start of each`() {
        val huge = EMOJI.repeat(100_000)
        val app = CrashApp(
            id = AppId("com", "fromwau", "echo$huge"),
            ownPackage = "com.fromwau.echo",
            recentLog = logOf("old", "up$huge"),
        )

        val report = app.reportOf(type = "Type$huge", message = "why$huge", where = "place$huge", trace = "trace$huge")

        val text = report.text()
        val bytes = text.encodeToByteArray()
        assertTrue(bytes.size in 200_000..MAX_BYTES, "${bytes.size} bytes")
        assertEquals(text, bytes.decodeToString())
        assertTrue(report.app.startsWith("echo$EMOJI"), report.app.take(20))
        assertTrue(report.type.startsWith("Type$EMOJI"), report.type.take(20))
        assertTrue(report.message.orEmpty().startsWith("why$EMOJI"), report.message.orEmpty().take(20))
        assertTrue(report.where.orEmpty().startsWith("place$EMOJI"), report.where.orEmpty().take(20))
        assertTrue(report.trace.startsWith("trace$EMOJI"), report.trace.take(20))
        assertTrue(report.recentLog.last().startsWith("INFO app: up$EMOJI"), report.recentLog.last().take(20))
    }

    @Test
    fun `showLog false leaves the lines out`() {
        val report = app(recentLog = logOf("up"), showLog = false).reportOf(IllegalStateException("boom"))

        assertEquals(emptyList(), report.recentLog)
    }

    private fun CrashReport.bytes(): Int = text().encodeToByteArray().size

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

    private companion object {
        const val MAX_BYTES = 262_144

        /** One character of four bytes in UTF-8. */
        const val EMOJI = "\uD83D\uDE00"
    }
}

/** An exception whose every description throws, as a broken `toString()` override does. */
internal class HostileException : Exception() {
    override val message: String
        get() = throw IllegalStateException("message")

    override fun toString(): String = throw IllegalStateException("toString")
}
