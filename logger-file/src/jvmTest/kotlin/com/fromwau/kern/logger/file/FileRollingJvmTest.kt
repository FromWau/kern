package com.fromwau.kern.logger.file

import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.exists
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val ROLLS = 10

/** Several sinks on one log that roll it at once, each from its own thread. */
class FileRollingJvmTest {
    private val dir = scratchDir()
    private val file = Path(dir, "app.log")

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively().assertSuccess()
    }

    @Test
    fun `sinks that roll one log at once write every line once`() {
        val rolling = Rolling(maxBytes = 4_000, keep = 10_000)
        val logged = ConcurrentLinkedQueue<String>()
        // A sink that finds the log being rolled writes on for 100 ms, so how much ten rolls take is up to the machine.
        val end = TimeSource.Monotonic.markNow() + 30.seconds
        List(4) { index ->
            thread {
                val sink = FileSink(file, rolling = rolling)
                var next = 0
                while (!numbered(ROLLS).exists() && end.hasNotPassedNow()) {
                    val messages = List(3) { "$index-${next++}" }
                    sink.writeBatch(messages.map { entry.copy(message = it) }, SinkConfig()).assertSuccess()
                    logged += messages
                }
                sink.close().assertSuccess()
            }
        }.forEach { it.join() }

        val rolled = generateSequence(1) { it + 1 }.map(::numbered).takeWhile { it.exists() }.toList()
        assertEquals(logged.sorted(), (rolled + file).flatMap { it.messages() }.sorted())
        assertTrue(rolled.size >= ROLLS, "rolled only ${rolled.size} times in 30 s")
        val longest = (rolled + file).flatMap { File(it.toString()).readLines() }.maxOf { it.length + 1 }
        for (log in rolled) {
            val size = File(log.toString()).length()
            assertTrue(size + longest > rolling.maxBytes, "$log was rolled with $size bytes, before it was full")
        }
    }

    private fun numbered(number: Int) = Path(dir, "app.log.$number")
}
