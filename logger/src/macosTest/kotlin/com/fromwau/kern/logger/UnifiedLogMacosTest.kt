package com.fromwau.kern.logger

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.fgets
import platform.posix.pclose
import platform.posix.popen
import platform.posix.usleep

/** What the unified log holds after an entry longer than the 1008 bytes it keeps whole. */
class UnifiedLogMacosTest {
    private val subsystem = "kern.test.${Random.nextLong(Long.MAX_VALUE)}"

    @Test
    fun `a long entry reaches the unified log whole`() {
        val lines = List(200) { "line $it of a long message" }

        val _ = unifiedLogWriter(subsystem).write(
            LogEntry(Instant.fromEpochSeconds(0), "app", LogLevel.ERROR, lines.joinToString("\n")),
            SinkConfig(LogLevel.VERBOSE),
        )

        assertEquals(lines, logged(last = lines.last()))
    }

    /** The lines under [subsystem], once [last] is one of them: the log takes them in on its own time. */
    private fun logged(last: String): List<String> {
        val started = TimeSource.Monotonic.markNow()
        while (true) {
            val lines = readLog()
            if (last in lines || started.elapsedNow() > 30.seconds) return lines
            val _ = usleep(500_000u)
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun readLog(): List<String> {
        val query = "log show --last 5m --info --debug --style json --predicate 'subsystem == \"$subsystem\"'"
        val stream = popen(query, "r") ?: error("no log to read")
        val read = StringBuilder()
        ByteArray(4_096).usePinned { buffer ->
            while (true) read.append(fgets(buffer.addressOf(0), 4_096, stream)?.toKString() ?: break)
        }
        val _ = pclose(stream)
        return Regex("\"eventMessage\" *: *\"(.*?)\"[,\\n]")
            .findAll(read)
            .flatMap { it.groupValues[1].split("\\n") }
            .toList()
    }
}
