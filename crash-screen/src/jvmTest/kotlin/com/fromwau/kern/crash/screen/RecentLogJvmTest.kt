package com.fromwau.kern.crash.screen

import com.fromwau.kern.logger.LogEntry
import com.fromwau.kern.logger.LogLevel
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.result.assertSuccess
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class RecentLogJvmTest {
    @Test
    fun `no line is lost where several loggers write at once`() {
        val recent = RecentLog(lines = WRITERS * LINES)

        val writers = List(WRITERS) { writer ->
            thread {
                repeat(LINES) { line ->
                    val entry = LogEntry(Instant.fromEpochSeconds(0), "app", LogLevel.INFO, "$writer.$line")
                    recent.write(entry, SinkConfig()).assertSuccess()
                }
            }
        }
        writers.forEach { it.join() }

        assertEquals(WRITERS * LINES, recent.lines().toSet().size)
    }

    private companion object {
        const val WRITERS = 4
        const val LINES = 250
    }
}
