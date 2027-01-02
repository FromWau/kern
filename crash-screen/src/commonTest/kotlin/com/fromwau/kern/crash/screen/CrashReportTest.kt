package com.fromwau.kern.crash.screen

import com.fromwau.kern.dirs.AppId
import com.fromwau.kern.logger.timeRenderer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

class CrashReportTest {
    @Test
    fun `the report names the type and message and carries the whole trace and the log lines`() {
        val thrown = IllegalArgumentException("no width")

        val report = someApp(recentLogOf(listOf("up", "slow"))).reportOf(thrown)

        assertEquals("echo", report.app)
        assertEquals("IllegalArgumentException", report.type.substringAfterLast('.'))
        assertEquals("no width", report.message)
        assertEquals(thrown.stackTraceToString(), report.trace)
        assertEquals(listOf("INFO    app - up", "INFO    app - slow"), report.recentLog.map { it.withoutTime() })
    }

    @Test
    fun `the text holds the type and message then the frame then the time then the trace then the log lines`() {
        val report = CrashReport(
            app = "echo",
            type = "IllegalStateException",
            message = "no track selected",
            where = "com.fromwau.echo.Queue.next(Queue.kt:42)",
            crashedAt = CRASHED_AT,
            trace = "the trace\n",
            recentLog = listOf("INFO bar: up", "WARN bar: slow"),
        )

        val expected = """
            |echo stopped: IllegalStateException: no track selected
            |at com.fromwau.echo.Queue.next(Queue.kt:42)
            |on 2027-01-01T23:10:04.512+01:00
            |
            |the trace
            |
            |The last log lines:
            |INFO bar: up
            |WARN bar: slow
            |
        """.trimMargin()
        assertEquals(expected, report.text(TIME_TEXT))
        assertEquals(expected, report.copy(trace = "the trace").text(TIME_TEXT))
    }

    @Test
    fun `the text leaves out what the report does not have`() {
        val report = CrashReport(
            app = "echo",
            type = "Error",
            message = null,
            where = null,
            crashedAt = null,
            trace = "the trace",
            recentLog = emptyList(),
        )

        assertEquals("echo stopped: Error\n\nthe trace\n", report.text())
    }

    @Test
    fun `without a frame the time follows the first line`() {
        val text = someReport(message = null).copy(where = null, trace = "the trace", recentLog = emptyList())
            .text(TIME_TEXT)

        assertEquals("echo stopped: IllegalStateException\non 2027-01-01T23:10:04.512+01:00\n\nthe trace\n", text)
    }

    @Test
    fun `a time that cannot be rendered is left out of the text`() {
        val report = someReport()

        val text = report.text { throw Error("no memory") }

        assertEquals(report.copy(crashedAt = null).text(), text)
    }

    @Test
    fun `the public text gives the time as a log line does`() {
        assertEquals(someReport().text(timeRenderer()), someReport().text())
    }

    @Test
    fun `a report made by hand has the time it was made`() {
        val before = Clock.System.now()
        val report = someApp().reportOf(IllegalStateException("boom"))

        assertTrue(assertNotNull(report.crashedAt) in before..Clock.System.now(), "${report.crashedAt}")
    }

    @Test
    fun `a clock that throws gives no time`() {
        val broken = object : Clock {
            override fun now(): Instant = throw Error("no memory")
        }

        assertNull(nowOrNull(broken))
    }

    @Test
    fun `a report at the limit leaves room for the longest time`() {
        val longest = "+1000000000-12-31T23:59:59.999+18:00:00"
        // Around its trace the text takes 22 bytes, and the line with the time 43.
        val whole = "x".repeat(MAX_BYTES - 65)

        val atLimit = someApp().reportOf("Error", message = null, where = null, CRASHED_AT, whole)
        val over = someApp().reportOf("Error", message = null, where = null, CRASHED_AT, whole + "x")

        assertEquals(whole, atLimit.trace)
        assertEquals(MAX_BYTES, atLimit.text { longest }.encodeToByteArray().size)
        assertTrue(" bytes cut here ..." in over.trace, "nothing is cut")
        assertTrue(over.text { longest }.encodeToByteArray().size <= MAX_BYTES)
    }

    @Test
    fun `a report whose message throws says so`() {
        val report = someApp().reportOf(HostileException())

        assertEquals("HostileException", report.type.substringAfterLast('.'))
        val message = report.message.orEmpty()
        assertTrue(message.startsWith("<the message threw ") && "IllegalStateException" in message, message)
        assertTrue(message in report.text(), report.text())
    }

    @Test
    fun `a report at the limit stays whole and one byte more cuts its trace in the middle`() {
        // Around its trace the text of this report takes 22 bytes.
        val whole = "x".repeat(MAX_BYTES - 22)

        val atLimit = someApp().reportOf("Error", message = null, where = null, crashedAt = null, whole)
        val over = someApp().reportOf("Error", message = null, where = null, crashedAt = null, whole + "x")

        assertEquals(whole, atLimit.trace)
        assertEquals(MAX_BYTES, atLimit.bytes())
        assertEquals("x".repeat(131_029) + "\n... 65 bytes cut here ...\n" + "x".repeat(131_029), over.trace)
    }

    @Test
    fun `a trace over the limit keeps its start and end`() {
        val trace = "first\n${EMOJI.repeat(100_000)}\nlast"

        val report = someApp().reportOf(type = "Error", message = null, where = null, crashedAt = null, trace = trace)

        assertTrue(report.bytes() in MAX_BYTES - 100..MAX_BYTES, "${report.bytes()} bytes")
        assertTrue(report.trace.startsWith("first\n$EMOJI"), report.trace.take(20))
        assertTrue(report.trace.endsWith("$EMOJI\nlast"), report.trace.takeLast(20))
    }

    @Test
    fun `a cut trace never holds half a character`() {
        val report = someApp().reportOf("Error", message = null, where = null, crashedAt = null, EMOJI.repeat(70_000))

        // 32,757 characters of four bytes are the most that fit in 131,029 bytes.
        val kept = EMOJI.repeat(32_757)
        assertEquals("$kept\n... 17944 bytes cut here ...\n$kept", report.trace)
    }

    @Test
    fun `a cut trace keeps the start of its last cause`() {
        val frames = "\tat x".repeat(30_000)
        val trace = "Error: top\n$frames\nCaused by: Middle\n$frames\nCaused by: Root: why\n$frames"

        val report = someApp().reportOf(type = "Error", message = "top", where = null, crashedAt = null, trace = trace)

        assertTrue(report.bytes() <= MAX_BYTES, "${report.bytes()} bytes")
        assertTrue(report.trace.startsWith("Error: top\n\tat x"), report.trace.take(20))
        assertTrue(" bytes cut here ...\nCaused by: Root: why\n\tat x" in report.trace, "no last cause")
    }

    @Test
    fun `a huge message keeps its start and leaves the trace its frames`() {
        // Two bytes each.
        val message = "\u00e9".repeat(200_000)
        val trace = "Error: $message\n\tat first\n\tat last"

        val report = someApp().reportOf("Error", message, where = "first", crashedAt = null, trace)

        val start = "\u00e9".repeat(8_160) + " ... 383680 bytes cut here ..."
        assertEquals(start, report.message)
        assertEquals("Error: $start\n\tat first\n\tat last", report.trace)
        assertEquals("first", report.where)
    }

    @Test
    fun `huge log lines keep their start and the newest of them stay`() {
        val messages = (10 until 50).map { "$it" + "x".repeat(9_988) }

        val recent = recentLogOf(messages)
        val report = someApp(recent).reportOf("Error", message = null, where = null, crashedAt = null, "trace")

        // Of each line 4,032 bytes stay, and 16 such lines fit in 64 KiB.
        val newest = recent.lines().takeLast(16).map { "${it.take(4_032)} ... ${it.length - 4_032} bytes cut here ..." }
        assertEquals(listOf("... 24 older lines cut here ...") + newest, report.recentLog)
        assertEquals("trace", report.trace)
    }

    @Test
    fun `a report with every part huge stays within the limit and keeps the start of each`() {
        val huge = EMOJI.repeat(100_000)
        val app = CrashApp(
            id = AppId("com", "fromwau", "echo$huge"),
            ownPackage = "com.fromwau.echo",
            recentLog = recentLogOf(listOf("old", "up$huge")),
        )

        val report = app.reportOf("Type$huge", "why$huge", "place$huge", CRASHED_AT, "trace$huge")

        val text = report.text()
        val bytes = text.encodeToByteArray()
        assertTrue(bytes.size in 200_000..MAX_BYTES, "${bytes.size} bytes")
        assertEquals(text, bytes.decodeToString())
        assertTrue(report.app.startsWith("echo$EMOJI"), report.app.take(20))
        assertTrue(report.type.startsWith("Type$EMOJI"), report.type.take(20))
        assertTrue(report.message.orEmpty().startsWith("why$EMOJI"), report.message.orEmpty().take(20))
        assertTrue(report.where.orEmpty().startsWith("place$EMOJI"), report.where.orEmpty().take(20))
        assertTrue(report.trace.startsWith("trace$EMOJI"), report.trace.take(20))
        val newest = report.recentLog.last().withoutTime()
        assertTrue(newest.startsWith("INFO    app - up$EMOJI"), newest.take(20))
    }

    @Test
    fun `showLog false leaves the lines out`() {
        val report = someApp(recentLogOf(listOf("up")), showLog = false).reportOf(IllegalStateException("boom"))

        assertEquals(emptyList(), report.recentLog)
    }

    private fun CrashReport.bytes(): Int = text().encodeToByteArray().size

    private companion object {
        const val MAX_BYTES = 262_144

        /** One character of four bytes in UTF-8. */
        const val EMOJI = "\uD83D\uDE00"
    }
}
