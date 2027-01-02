package com.fromwau.kern.crash.screen

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SavedReportTest {
    @Test
    fun `a saved report loads as it was`() {
        val report = someReport()
        val withoutExtras = report.copy(message = null, where = null, crashedAt = null, recentLog = emptyList())

        assertEquals(report, savedReportOrNull(report.toSavedText()))
        assertEquals(withoutExtras, savedReportOrNull(withoutExtras.toSavedText()))
    }

    @Test
    fun `a report with an unknown field still loads`() {
        val text = someReport().toSavedText().replaceFirst("{", """{"later":{"a":[1,2]},""")

        assertEquals(someReport(), savedReportOrNull(text))
    }

    @Test
    fun `a report without a time or with a broken one loads without it`() {
        val report = someReport()
        val text = report.toSavedText()
        val saved = "\"crashedAt\":\"2027-01-01T22:10:04.512Z\""
        assertTrue(saved in text, text)

        val broken = listOf("\"\"", "\"yesterday\"", "\"2027-13-41T99:10:04Z\"", "null")
            .map { text.replace(saved, "\"crashedAt\":$it") } + text.replace("$saved,", "")

        for (each in broken) assertEquals(report.copy(crashedAt = null), savedReportOrNull(each), each)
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
    fun `the largest report with huge log lines is within what a store reads and loads as it was`() {
        // The logger escapes control characters itself. Of what it leaves, a quote takes the most in JSON.
        val quotes = "\"".repeat(200_000)
        assertLargestLoads(recentLogOf(List(20) { if (it % 5 == 0) worst else quotes }))
    }

    @Test
    fun `the largest report with very many log lines is within what a store reads and loads as it was`() {
        assertLargestLoads(recentLogOf(List(3_000) { "" }))
    }

    /** A control character takes six bytes in JSON, the most any character of one byte does. */
    private val worst = "\u0001".repeat(200_000)

    private fun assertLargestLoads(recentLog: RecentLog) {
        // Without the message in it, which would be cut there too and leave the trace far below the limit.
        val trace = "\u0002".repeat(300_000)
        val report = someApp(recentLog).reportOf(type = worst, message = worst, where = worst, CRASHED_AT, trace)
        val text = report.toSavedText()

        val size = text.encodeToByteArray().size
        assertTrue(size in MAX_SAVED_BYTES / 2..MAX_SAVED_BYTES, "$size bytes")
        assertEquals(report, savedReportOrNull(text))
    }
}
