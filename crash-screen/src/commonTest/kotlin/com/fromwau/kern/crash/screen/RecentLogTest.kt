package com.fromwau.kern.crash.screen

import com.fromwau.kern.logger.LogEntry
import com.fromwau.kern.logger.LogLevel
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.result.assertSuccess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class RecentLogTest {
    @Test
    fun `it keeps the newest lines it is given room for with the oldest first`() {
        val recent = RecentLog(lines = 2)

        for (message in listOf("one", "two", "three")) recent.log(entry(message))

        assertEquals(listOf("INFO app: two", "INFO app: three"), recent.lines())
    }

    @Test
    fun `it keeps 40 lines by default`() {
        val recent = RecentLog()

        repeat(50) { recent.log(entry("$it")) }

        assertEquals((10 until 50).map { "INFO app: $it" }, recent.lines())
    }

    @Test
    fun `room for less than one line keeps none`() {
        val recent = RecentLog(lines = -1)

        recent.log(entry("one"))

        assertEquals(emptyList(), recent.lines())
    }

    @Test
    fun `a line carries the fields and the typed error and what was thrown`() {
        val recent = RecentLog()
        val late = IllegalStateException("late")

        recent.log(
            entry("slow").copy(
                level = LogLevel.WARN,
                fields = mapOf("surface" to "bar"),
                throwable = late,
                error = TooSlow,
            ),
        )

        assertEquals(listOf("WARN app: slow surface=bar error=TooSlow ($late)"), recent.lines())
    }

    @Test
    fun `an entry whose throwable cannot be printed still makes a line`() {
        val recent = RecentLog()

        recent.log(entry("slow").copy(throwable = HostileException()))

        assertEquals(listOf("INFO app: slow (<toString() threw IllegalStateException>)"), recent.lines())
    }

    private fun RecentLog.log(entry: LogEntry) = write(entry, SinkConfig()).assertSuccess()

    private fun entry(message: String) = LogEntry(Instant.fromEpochSeconds(0), "app", LogLevel.INFO, message)

    private data object TooSlow : ResultError
}
