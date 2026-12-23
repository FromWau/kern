@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.logger.file

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.FileType
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.logger.SinkError
import com.fromwau.kern.logger.SinkFailure
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.withFileSizeLimit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.TestTimeSource
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import kotlinx.coroutines.test.runTest
import platform.posix.F_OK
import platform.posix.access
import platform.posix.chmod

class FileSinkLinuxTest {
    private val logger = testLogger()
    private val dir = scratchDir()
    private val file = Path(dir, "app.log")

    @AfterTest
    fun cleanup() {
        val _ = logger.close()
        dir.deleteRecursively().assertSuccess()
    }

    @Test
    fun `a write the disk refuses fails with the system's exception`() {
        val sink = FileSink(file)
        sink.write(entry.copy(message = "fills it"), SinkConfig()).assertSuccess()
        val size = file.readRaw().length.toLong()

        val written = withFileSizeLimit(bytes = size) { sink.write(entry, SinkConfig()) }
        val _ = sink.close()

        val dropped = written.assertError<SinkError.Dropped>()
        val refused = assertIs<FileError.WriteFailed>(dropped.error)
        assertEquals(file, refused.path)
        assertEquals(SystemCause.FileTooLarge, refused.cause)
        assertEquals("$file: File too large", refused.exception?.message)
    }

    @Test
    fun `a batch the file size limit cuts short and that is retried puts each line in the file once`() {
        val sink = FileSink(file)
        val batch = listOf("first", "second", "third").map { entry.copy(message = it) }
        val firstLine = lineBytes(dir, batch[0]).toLong()

        val failed = withFileSizeLimit(bytes = firstLine + 5) { sink.writeBatch(batch, SinkConfig()) }
        val retried = sink.writeBatch(batch, SinkConfig())
        val _ = sink.close()

        val cutShort = FileError.PartlyWritten(file, firstLine + 5, SystemCause.FileTooLarge, errno = 27)
        assertEquals(Err(SinkError.Dropped(cutShort)), failed)
        assertEquals(Ok(Unit), retried)
        assertEquals(listOf("first", "second", "third"), file.messages())
    }

    @Test
    fun `a folder that may no longer be searched leaves the open file in use`() {
        val folder = Path(dir, "logs")
        val log = Path(folder, "app.log")
        val time = TestTimeSource()
        val sink = testFileSink(log, timeSource = time)
        sink.write(entry.copy(message = "one"), SinkConfig()).assertSuccess()

        chmod(folder.toString(), 0.convert())
        try {
            // Root may search it anyway, which leaves nothing to observe.
            if (access(log.toString(), F_OK) == 0) return
            time += FILE_CHECK_INTERVAL * 2
            val second = sink.write(entry.copy(message = "two"), SinkConfig())
            val _ = sink.close()

            assertEquals(Ok(Unit), second)
        } finally {
            chmod(folder.toString(), 0b111_000_000.convert())
        }
        assertEquals(listOf("one", "two"), log.messages())
    }

    @Test
    fun `a full disk shows in the sink's health`() = runTest {
        val installed = logger.addOrFail(FileSink(file, onFailure = SinkFailure.Drop()))

        withFileSizeLimit(bytes = 4) {
            logger.tag("app").i { "lost" }
            eventually { installed.health.value.failures > 0 }
        }

        val dropped = assertIs<SinkError.Dropped>(installed.health.value.lastError)
        assertIs<FileError.PartlyWritten>(dropped.error)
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
