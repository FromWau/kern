package com.fromwau.kern.logger.file

import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.fs.writer
import com.fromwau.kern.logger.DropPolicy
import com.fromwau.kern.logger.LogFormat
import com.fromwau.kern.logger.LogLevel
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.logger.SinkFailure
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource
import java.nio.file.Path as JavaPath

/** That logging never asks about a file it did not open, which waits when that file's mount does not answer. */
class ForeignDescriptorsAndroidTest {
    private val dir = scratchDir()
    private val file = Path(dir, "app.log")

    @AfterTest
    fun cleanup() {
        dir.deleteRecursively().assertSuccess()
    }

    @Test
    fun `a log written through a rotation and a delete looks at no descriptor but its own`() {
        val log = Paths.get("$file")
        var rotated = 0
        val looks = mutableListOf<String>()
        beforeDescriptorLook { link -> looks.add(Files.readSymbolicLink(link).toString()) }
        try {
            val folder = dir.writer().assertSuccess()
            for (calls in listOf(file.logCalls(), folder.logCalls("app.log"))) {
                // Past the time after which the sink looks at its path again.
                val time = TestTimeSource()
                val sink = FileAppender(
                    file,
                    LogFormat.TEXT,
                    name = "file",
                    SinkFailure.Retry(),
                    capacity = 10_000,
                    DropPolicy.LeastSevere,
                    rolling = null,
                    time,
                    calls,
                )
                val config = SinkConfig(LogLevel.VERBOSE)
                sink.write(entry, config).assertSuccess()
                Files.move(log, Paths.get("$log.${rotated++}"))
                time += 1.minutes
                sink.write(entry, config).assertSuccess()
                Files.delete(log)
                time += 1.minutes
                sink.write(entry, config).assertSuccess()
                sink.close().assertSuccess()
            }
            folder.close()
        } finally {
            beforeDescriptorLook(null)
        }

        assertEquals(emptyList(), looks.filterNot { it.startsWith("$file") }.distinct())
    }

    /** Sets kern:fs's own test hook, which is internal to that module. */
    @Suppress("UNCHECKED_CAST")
    private fun beforeDescriptorLook(look: ((JavaPath) -> Unit)?) {
        val hooks = Class.forName("com.fromwau.kern.fs.Appending_androidKt")
        val hook = hooks.getMethod("getTestBeforeDescriptorLook").invoke(null)
        (hook as AtomicReference<((JavaPath) -> Unit)?>).set(look)
    }
}
