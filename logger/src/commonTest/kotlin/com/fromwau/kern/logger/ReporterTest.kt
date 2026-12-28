package com.fromwau.kern.logger

import com.fromwau.kern.test.support.realDelay
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.test.runTest

/** Where the logger's own trouble is told, and when again. */
class ReporterTest {
    private val taken = mutableListOf<String>()
    private val printed = mutableListOf<String>()

    private fun reporter(onReport: ((LoggerReport) -> Unit)?) = Reporter({ printed += it }) { onReport }

    private fun Reporter.tell(message: String) =
        report(message) { LoggerReport.Threw(sink = null, IllegalStateException(message), it) }

    @Test
    fun `a report that onReport takes goes nowhere else`() {
        reporter { taken += it.text }.tell("first")

        assertEquals(listOf("kern.logger: first"), taken.toList())
        assertEquals(emptyList(), printed.toList())
    }

    @Test
    fun `a report goes to standard error without onReport`() {
        reporter(onReport = null).tell("first")

        assertEquals(listOf("kern.logger: first"), printed.toList())
    }

    @Test
    fun `a report and what onReport threw at it go to standard error`() {
        reporter { error("cannot tell") }.tell("first")

        assertEquals(2, printed.size)
        assertEquals("kern.logger: first", printed[0])
        assertTrue(printed[1].startsWith("kern.logger: onReport threw\n"), printed[1])
        assertContains(printed[1], "cannot tell")
    }

    @Test
    fun `what onReport causes itself goes to standard error and not back to it`() {
        lateinit var reporter: Reporter
        reporter = reporter {
            taken += it.text
            reporter.tell("again")
        }

        reporter.tell("first")

        assertEquals(listOf("kern.logger: first"), taken.toList())
        assertEquals(listOf("kern.logger: again"), printed.toList())
    }

    @Test
    fun `a report that standard error fails on is lost alone`() {
        var calls = 0
        val reporter = Reporter({ if (++calls == 1) throw NotImplementedError("closed") else printed += it }) { null }

        reporter.tell("first")
        reporter.tell("second")

        assertEquals(listOf("kern.logger: second"), printed.toList())
    }

    @Test
    fun `a drop is the first again once a sink wrote after the quiet time`() = runTest {
        val reporter = reporter(onReport = null)
        assertTrue(reporter.isFirstDrop("sink"))
        reporter.wrote("sink", quiet = 1.minutes)
        assertFalse(reporter.isFirstDrop("sink"))

        realDelay(20.milliseconds)
        reporter.wrote("sink", quiet = 10.milliseconds)

        assertTrue(reporter.isFirstDrop("sink"))
    }
}
