@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.logger.file

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.FileType
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.logger.SinkError
import com.fromwau.kern.logger.SinkFailure
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.assertError
import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.withFileSizeLimit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import kotlinx.io.files.Path

class FileSinkLinuxTest {
    private val logger = testLogger()
    private val dir = newTempDir()
    private val file = Path(dir, "app.log")

    @AfterTest
    fun cleanup() {
        val _ = logger.close()
        dir.deleteTree()
    }

    @Test
    fun `a write the disk refuses fails with the system's exception`() {
        val sink = FileSink(file)

        val written = withFileSizeLimit(bytes = 4) { sink.write(entry, SinkConfig()) }
        val _ = sink.close()

        val dropped = written.assertError<SinkError.Dropped>()
        val refused = assertIs<FileError.WriteFailed>(dropped.error)
        assertEquals(file, refused.path)
        assertEquals(SystemCause.FileTooLarge, refused.cause)
        assertEquals("$file: File too large", refused.exception?.message)
    }

    @Test
    fun `a full disk shows in the sink's health`() = runTest {
        val installed = logger.addOrFail(FileSink(file, onFailure = SinkFailure.Drop()))

        withFileSizeLimit(bytes = 4) {
            logger.tag("app").i { "lost" }
            eventually { installed.health.value.failures > 0 }
        }

        val dropped = assertIs<SinkError.Dropped>(installed.health.value.lastError)
        assertIs<FileError.WriteFailed>(dropped.error)
    }

    @Test
    fun `a device at the path fails with NotRegularFile`() {
        val device = Path("/dev/full")
        val sink = FileSink(device)

        val written = sink.write(entry, SinkConfig())
        val _ = sink.close()

        assertEquals(Err(SinkError.Dropped(FileError.NotRegularFile(device, FileType.CharacterDevice))), written)
    }
}
