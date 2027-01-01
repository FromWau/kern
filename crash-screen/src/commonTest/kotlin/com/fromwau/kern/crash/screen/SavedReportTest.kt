package com.fromwau.kern.crash.screen

import com.fromwau.kern.text.utf8Size
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SavedReportTest {
    @Test
    fun `a saved report loads as it was`() {
        val report = someReport()
        val withoutExtras = report.copy(message = null, where = null, recentLog = emptyList())

        assertEquals(report, savedReportOrNull(report.toSavedText()))
        assertEquals(withoutExtras, savedReportOrNull(withoutExtras.toSavedText()))
    }

    @Test
    fun `a report with an unknown field still loads`() {
        val text = someReport().toSavedText().replaceFirst("{", """{"later":{"a":[1,2]},""")

        assertEquals(someReport(), savedReportOrNull(text))
    }

    @Test
    fun `a text that holds no report is null`() {
        val saved = someReport().toSavedText()

        val broken = listOf("", "null", "[]", "{}", "not JSON", saved.dropLast(1), saved.replace("\"trace\"", "\"t\""))

        assertEquals(emptyList(), broken.filter { savedReportOrNull(it) != null })
    }

    @Test
    fun `a report of another version is null`() {
        val text = someReport().toSavedText()
        val other = text.replace("\"version\":1", "\"version\":2")

        assertTrue(other != text)
        assertNull(savedReportOrNull(other))
    }

    @Test
    fun `a huge message is cut and says so`() {
        val loaded = assertNotNull(savedReportOrNull(someReport(message = "m".repeat(1_000_000)).toSavedText()))

        val message = assertNotNull(loaded.message)
        assertTrue(message.startsWith("mmm"))
        assertTrue(message.endsWith(" ... cut here"))
        assertTrue(message.length < 20_000)
    }

    @Test
    fun `a huge log line is cut and the lines around it stay`() {
        val lines = listOf("before", "x".repeat(1_000_000), "after")

        val loaded = assertNotNull(savedReportOrNull(someReport(recentLog = lines).toSavedText())).recentLog

        assertEquals(listOf("before", "after"), listOf(loaded.first(), loaded.last()))
        assertEquals(3, loaded.size)
        assertTrue(loaded[1].endsWith(" ... cut here"))
    }

    @Test
    fun `of a huge log the newest lines stay`() {
        val lines = List(100) { "$it " + "x".repeat(10_000) }

        val loaded = assertNotNull(savedReportOrNull(someReport(recentLog = lines).toSavedText())).recentLog

        assertTrue(loaded.size in 1..<lines.size)
        assertEquals(lines.takeLast(loaded.size), loaded)
    }

    @Test
    fun `the largest report is within what a store reads back`() {
        // A control character takes six bytes in JSON, the most any character of one byte does.
        val worst = "\u0001".repeat(256 * 1024)
        val longLines = CrashReport(worst, worst, worst, worst, worst, List(40) { worst })
        val manyLines = longLines.copy(recentLog = List(300_000) { "" })

        assertTrue(longLines.toSavedText().utf8Size() <= MAX_SAVED_BYTES)
        assertTrue(manyLines.toSavedText().utf8Size() <= MAX_SAVED_BYTES)
    }
}

internal fun someReport(
    message: String? = "no \"track\" selected\nat all",
    recentLog: List<String> = listOf("INFO bar: up", "WARN bar: slow"),
): CrashReport = CrashReport(
    app = "echo",
    type = "IllegalStateException",
    message = message,
    where = "com.fromwau.echo.Queue.next(Queue.kt:42)",
    trace = "IllegalStateException: no track selected\n\tat com.fromwau.echo.Queue.next(Queue.kt:42)\n",
    recentLog = recentLog,
)
