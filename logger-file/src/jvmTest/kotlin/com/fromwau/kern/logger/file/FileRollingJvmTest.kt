package com.fromwau.kern.logger.file

import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.exists
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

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
        val perSink = 3_000
        val rolling = Rolling(maxBytes = 4_000, keep = 10_000)
        List(4) { index ->
            thread {
                val sink = FileSink(file, rolling = rolling)
                for (first in 0 until perSink step 3) {
                    val batch = (first until first + 3).map { entry.copy(message = "$index-$it") }
                    sink.writeBatch(batch, SinkConfig()).assertSuccess()
                }
                sink.close().assertSuccess()
            }
        }.forEach { it.join() }

        val numbered = generateSequence(1) { it + 1 }.map { Path(dir, "app.log.$it") }
        val logs = listOf(file) + numbered.takeWhile { it.exists() }
        val written = logs.flatMap { it.messages() }
        assertTrue(logs.size > 10, "rolled only ${logs.size - 1} times")
        assertEquals((0 until 4).flatMap { index -> (0 until perSink).map { "$index-$it" } }.sorted(), written.sorted())
    }
}
