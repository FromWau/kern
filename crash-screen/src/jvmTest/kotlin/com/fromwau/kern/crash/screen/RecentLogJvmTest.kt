package com.fromwau.kern.crash.screen

import com.fromwau.kern.logger.LogEntry
import com.fromwau.kern.logger.LogLevel
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.result.assertSuccess
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Instant

class RecentLogJvmTest {
    @Test
    fun `no line is lost where several loggers write at once`() {
        val recent = RecentLog(lines = WRITERS * LINES)

        recent.writers().forEach { it.join() }

        assertEquals(WRITERS * LINES, recent.lines().toSet().size)
    }

    @Test
    fun `a reader beside the writers sees whole lines in order and never more than there is room for`() {
        val recent = RecentLog(lines = ROOM)

        val writers = recent.writers()
        do {
            val areWriting = writers.any { it.isAlive }
            val seen = recent.lines()
            assertTrue(seen.size <= ROOM, "$seen")
            val written = seen.map { line -> WHOLE_LINE.matchEntire(line)?.groupValues ?: fail("not whole: $line") }
            for (ofOneWriter in written.groupBy { it[1] }.values) {
                val numbers = ofOneWriter.map { it[2].toInt() }
                assertEquals(numbers.distinct().sorted(), numbers)
            }
        } while (areWriting)

        assertEquals(ROOM, recent.lines().size)
    }

    private fun RecentLog.writers(): List<Thread> = List(WRITERS) { writer ->
        thread {
            repeat(LINES) { line ->
                val entry = LogEntry(Instant.fromEpochSeconds(0), "app", LogLevel.INFO, "$writer.$line")
                write(entry, SinkConfig()).assertSuccess()
            }
        }
    }

    private companion object {
        const val WRITERS = 4
        const val LINES = 2_000
        const val ROOM = 10
        val WHOLE_LINE = Regex("""INFO app: (\d+)\.(\d+)""")
    }
}
