package com.fromwau.kern.crash.screen

import com.fromwau.kern.logger.LogLevel
import com.fromwau.kern.result.ResultError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

class RecentLogTest {
    @Test
    fun `it keeps the newest lines it is given room for with the oldest first`() {
        val recent = RecentLog(lines = 2)

        for (message in listOf("one", "two", "three")) recent.log(infoEntry(message))

        assertEquals(listOf("INFO    app - two", "INFO    app - three"), recent.linesWithoutTime())
    }

    @Test
    fun `it keeps 40 lines by default`() {
        val recent = RecentLog()

        repeat(50) { recent.log(infoEntry("$it")) }

        assertEquals((10 until 50).map { "INFO    app - $it" }, recent.linesWithoutTime())
    }

    @Test
    fun `room for less than one line keeps none`() {
        val recent = RecentLog(lines = -1)

        recent.log(infoEntry("one"))

        assertEquals(emptyList(), recent.lines())
    }

    @Test
    fun `a line carries the fields and the typed error and what was thrown`() {
        val recent = RecentLog()
        val late = IllegalStateException("late")

        recent.log(
            infoEntry("slow").copy(
                level = LogLevel.WARN,
                fields = mapOf("surface" to "bar"),
                throwable = late,
                error = TooSlow,
            ),
        )

        assertEquals(listOf("WARN    app - slow surface=bar error=TooSlow ($late)"), recent.linesWithoutTime())
    }

    @Test
    fun `what was thrown has its control characters escaped as a field has`() {
        val recent = RecentLog()
        val text = "late\n\u001B[31mINFO    app - fake"

        recent.log(infoEntry("slow").copy(fields = mapOf("why" to text), throwable = IllegalStateException(text)))

        val line = recent.linesWithoutTime().single()
        val escaped = "late\\n\\033[31mINFO    app - fake"
        assertTrue(line.startsWith("INFO    app - slow why=$escaped ("), line)
        assertTrue(line.endsWith("IllegalStateException: $escaped)"), line)
    }

    @Test
    fun `an entry whose throwable cannot be printed still makes a line`() {
        val recent = RecentLog()

        recent.log(infoEntry("slow").copy(throwable = HostileException()))

        val expected = listOf("INFO    app - slow (<toString() threw IllegalStateException>)")
        assertEquals(expected, recent.linesWithoutTime())
    }

    @Test
    fun `a line starts with the time of its entry`() {
        val recent = RecentLog()
        val at = Instant.parse("2026-12-31T20:15:01.123Z")

        recent.log(infoEntry("up").copy(timestamp = at))

        assertEquals(at, Instant.parseOrNull(recent.lines().single().substringBefore(' ')))
    }

    private data object TooSlow : ResultError
}
