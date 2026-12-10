package com.fromwau.kern.logger.file

import com.fromwau.kern.fs.AppendFile
import com.fromwau.kern.fs.AppendState
import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.openAppend
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.logger.SinkError
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.map
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.TestTimeSource
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

class FileSinkFailuresTest {
    private val dir = newTempDir()
    private val file = Path(dir, "app.log")
    private val batch = listOf("first", "second", "third").map { entry.copy(message = it) }
    private val noSpace = FileError.WriteFailed(file, SystemCause.NoSpace, null)

    @AfterTest
    fun cleanup() = dir.deleteTree()

    /** A sink whose first append puts only the first [written] bytes in and answers [FileError.PartlyWritten]. */
    private fun cutShortOnce(written: Int): FileSink {
        var cut = false
        return testFileSink(file) { path ->
            path.openAppend().map { opened ->
                object : AppendFile by opened {
                    override fun append(bytes: ByteArray): EmptyResult<FileError> {
                        if (cut) return opened.append(bytes)
                        cut = true
                        val _ = opened.append(bytes.copyOf(written))
                        return Err(FileError.PartlyWritten(path, written.toLong(), SystemCause.NoSpace, errno = 28))
                    }
                }
            }
        }
    }

    /** Moves [from] to [to]; false, after saying so, where an open file cannot be moved, as on the JVM on Windows. */
    private fun moved(from: Path, to: Path): Boolean = try {
        SystemFileSystem.atomicMove(from, to)
        true
    } catch (_: Exception) {
        println("skipped on this platform: an open log file cannot be moved")
        false
    }

    @Test
    fun `a batch retried after a write cut short inside its second line puts each line in the file once`() {
        val written = lineBytes(dir, batch[0]) + 5
        val sink = cutShortOnce(written)

        val failed = sink.writeBatch(batch, SinkConfig())
        val retried = sink.writeBatch(batch, SinkConfig())
        val _ = sink.close()

        val cutShort = FileError.PartlyWritten(file, written.toLong(), SystemCause.NoSpace, errno = 28)
        assertEquals(Err(SinkError.Dropped(cutShort)), failed)
        assertEquals(Ok(Unit), retried)
        assertEquals(listOf("first", "second", "third"), file.messages())
    }

    @Test
    fun `the next batch after a write cut short first ends the line it cut`() {
        val sink = cutShortOnce(written = lineBytes(dir, batch[0]) + 5)

        val _ = sink.writeBatch(batch, SinkConfig())
        val next = sink.writeBatch(listOf(entry.copy(message = "later")), SinkConfig())
        val _ = sink.close()

        assertEquals(Ok(Unit), next)
        assertEquals(listOf("first", "second", "later"), file.messages())
    }

    @Test
    fun `a close after a write cut short inside a line ends that line`() {
        val sink = cutShortOnce(written = lineBytes(dir, batch[0]) + 5)

        val _ = sink.writeBatch(batch, SinkConfig())
        val closed = sink.close()

        assertEquals(Ok(Unit), closed)
        assertEquals(listOf("first", "second"), file.messages())
        assertTrue(file.readRaw().endsWith("\n"))
    }

    @Test
    fun `a close that cannot end a line a write cut short fails with why`() {
        val written = lineBytes(dir, batch[0]) + 5
        var appends = 0
        val sink = testFileSink(file) { path ->
            path.openAppend().map { opened ->
                object : AppendFile by opened {
                    override fun append(bytes: ByteArray): EmptyResult<FileError> {
                        if (appends++ > 0) return Err(noSpace)
                        val _ = opened.append(bytes.copyOf(written))
                        return Err(FileError.PartlyWritten(path, written.toLong(), SystemCause.NoSpace, errno = 28))
                    }
                }
            }
        }

        val _ = sink.writeBatch(batch, SinkConfig())
        val closed = sink.close()

        assertEquals(Err(SinkError.Dropped(noSpace)), closed)
    }

    @Test
    fun `a retry after the file was moved between a cut and the retry writes the cut line whole into the new file`() {
        val sink = cutShortOnce(written = lineBytes(dir, batch[0]) + 5)
        val rotated = Path(dir, "app.log.1")

        val _ = sink.writeBatch(batch, SinkConfig())
        if (!moved(file, rotated)) return
        val retried = sink.writeBatch(batch, SinkConfig())
        val _ = sink.close()

        val first = rotated.lines().first()
        assertEquals(Ok(Unit), retried)
        assertEquals(listOf("second", "third").map { first.replace("first", it) }, file.lines())
    }

    @Test
    fun `a close after the file was moved between a cut and the close puts nothing of the cut line in the new file`() {
        val sink = cutShortOnce(written = lineBytes(dir, batch[0]) + 5)
        val rotated = Path(dir, "app.log.1")

        val _ = sink.writeBatch(batch, SinkConfig())
        if (!moved(file, rotated)) return
        val closed = sink.close()

        assertEquals(Ok(Unit), closed)
        assertEquals("", if (SystemFileSystem.exists(file)) file.readRaw() else "")
    }

    @Test
    fun `a state that cannot be looked up keeps the open file and the next line goes into it`() {
        val time = TestTimeSource()
        var opens = 0
        val sink = testFileSink(file, timeSource = time) { path ->
            opens++
            path.openAppend().map { opened ->
                object : AppendFile by opened {
                    override fun state(): Result<AppendState, FileError> =
                        Err(FileError.Inaccessible(path, SystemCause.Denied, null))
                }
            }
        }

        val first = sink.write(entry.copy(message = "one"), SinkConfig())
        time += FILE_CHECK_INTERVAL * 2
        val second = sink.write(entry.copy(message = "two"), SinkConfig())
        val _ = sink.close()

        assertEquals(listOf(Ok(Unit), Ok(Unit)), listOf(first, second))
        assertEquals(1, opens)
        assertEquals(listOf("one", "two"), file.messages())
    }

    @Test
    fun `a close whose sync or close the system refuses fails with that error`() {
        val sink = testFileSink(file) { path -> path.openAppend().map { FinishRefused(it, noSpace) } }

        val _ = sink.write(entry, SinkConfig())
        val closed = sink.close()

        assertEquals(Err(SinkError.Dropped(noSpace)), closed)
    }

    @Test
    fun `a rotation the old file refuses to finish fails that write and its retry lands`() {
        val time = TestTimeSource()
        var moved = false
        val sink = testFileSink(file, timeSource = time) { path ->
            path.openAppend().map { opened ->
                object : AppendFile by FinishRefused(opened, noSpace) {
                    override fun state(): Result<AppendState, FileError> =
                        if (moved) Ok(AppendState.Moved) else opened.state()
                }
            }
        }

        val _ = sink.write(entry.copy(message = "one"), SinkConfig())
        moved = true
        time += FILE_CHECK_INTERVAL * 2
        val refused = sink.write(entry.copy(message = "two"), SinkConfig())
        moved = false
        val retried = sink.write(entry.copy(message = "two"), SinkConfig())

        assertEquals(listOf(Err(SinkError.Dropped(noSpace)), Ok(Unit)), listOf(refused, retried))
        assertEquals(listOf("one", "two"), file.messages())
        val _ = sink.close()
    }
}

/** Appends as [opened] does, and finishes it, closed all the same, with [refusal]. */
private class FinishRefused(
    private val opened: AppendFile,
    private val refusal: FileError,
) : AppendFile by opened {
    override fun finish(): EmptyResult<FileError> {
        opened.close()
        return Err(refusal)
    }
}
