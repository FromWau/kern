package com.fromwau.kern.logger

import com.fromwau.kern.result.assertSuccess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource
import android.util.Log as Logcat

/** What logcat holds after an entry longer than the 4068 bytes it takes in one, of which it cuts a long line off. */
class LogcatAndroidTest {
    private val tag = "kern${System.nanoTime()}"

    @Test
    fun `a long line of a WTF entry reaches logcat whole and its stack trace follows`() {
        val message = (0..<2_000).joinToString("") { "a$it" }
        val failure = IllegalStateException("failed")

        write(LogLevel.WTF, message, failure)

        val trace = Logcat.getStackTraceString(failure).trimEnd().lines()
        assertEquals(message + trace.joinToString(""), logged(last = trace.last()).joinToString(""))
    }

    @Test
    fun `a long line of characters of several bytes reaches logcat whole`() {
        // Numbered, as logcat leaves out a piece that is the same as the one before it.
        val message = (0..<2_000).joinToString("") { "\u65E5\u672C\u8A9E$it" }

        write(LogLevel.WARN, "$message\nend")

        assertEquals(message + "end", logged(last = "end").joinToString(""))
    }

    @Test
    fun `a long message is logged once when its throwable cannot be rendered`() {
        val message = List(200) { "line $it of a long message" }
        val broken = object : RuntimeException() {
            override fun toString(): String = error("no text")
        }

        write(LogLevel.ERROR, message.joinToString("\n"), broken)

        assertEquals(message, logged(last = message.last()).take(message.size))
        assertEquals(1, logged(last = message.last()).count { it == message.first() })
    }

    private fun write(level: LogLevel, message: String, throwable: Throwable? = null) {
        val entry = LogEntry(Instant.fromEpochSeconds(0), tag, level, message, throwable = throwable)
        PlatformSink().write(entry, SinkConfig(LogLevel.VERBOSE)).assertSuccess()
    }

    /** The lines under [tag], once [last] is one of them: logd takes them in on its own time. */
    private fun logged(last: String): List<String> {
        val started = TimeSource.Monotonic.markNow()
        while (true) {
            val lines = readLogcat()
            if (last in lines || started.elapsedNow() > 10.seconds) return lines
            Thread.sleep(100)
        }
    }

    private fun readLogcat(): List<String> = ProcessBuilder(
        "timeout", "10", "logcat", "-d", "-v", "raw", "-s", "$tag:V",
    )
        .redirectErrorStream(true)
        .start()
        .inputStream
        .bufferedReader()
        .readLines()
        .filterNot { it.startsWith("--------- ") }
}
