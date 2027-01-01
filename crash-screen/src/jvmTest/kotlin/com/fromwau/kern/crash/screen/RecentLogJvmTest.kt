package com.fromwau.kern.crash.screen

import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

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
            repeat(LINES) { line -> log(infoEntry("$writer.$line")) }
        }
    }

    private companion object {
        const val WRITERS = 4
        const val LINES = 1_000
        const val ROOM = 10
        val WHOLE_LINE = Regex("""\S+ INFO    app - (\d+)\.(\d+)""")
    }
}
