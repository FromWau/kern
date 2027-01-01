package com.fromwau.kern.crash.screen

import kotlin.test.Test
import kotlin.test.assertEquals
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
    fun `the largest reports an app makes are within what a store reads and load as they were`() {
        // A control character takes six bytes in JSON, the most any character of one byte does.
        val worst = "\u0001".repeat(200_000)
        val recentLogs = listOf(recentLogOf(List(20) { worst }), recentLogOf(List(3_000) { "" }))

        for (recentLog in recentLogs) {
            val report = someApp(recentLog).reportOf(type = worst, message = worst, where = worst, trace = worst)
            val text = report.toSavedText()

            assertTrue(text.encodeToByteArray().size <= MAX_SAVED_BYTES, "${text.length} characters")
            assertEquals(report, savedReportOrNull(text))
        }
    }
}
