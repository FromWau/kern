package com.fromwau.kern.logger.file

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.FileInfo
import com.fromwau.kern.fs.delete
import com.fromwau.kern.fs.moveTo
import com.fromwau.kern.fs.permissions
import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.TestTimeSource

/** Who may read a log and its lock once a [FileSink] has rolled it. */
class FileRollingPermissionsTest {
    private val dir = newTempDir()
    private val file = Path(dir, "app.log")
    private val lock = Path(dir, ".app.log.lock")
    private val time = TestTimeSource()

    // Windows native has no permission bits.
    private val hasModes = dir.permissions().assertSuccess() != null

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    private fun rolled(number: Int): Path = Path(dir, "app.log.$number")

    private fun mode(path: Path): String = path.permissions().assertSuccess().toString()

    /** A sink that by default rolls before every entry but the first of an empty file. */
    private fun sink(maxBytes: Long = 1): FileSink =
        FileSink(file, rolling = Rolling(maxBytes, keep = 3)).also { it.timeSource = time }

    private fun FileSink.log(times: Int = 1) =
        repeat(times) { write(entry, SinkConfig()).assertSuccess() }

    private fun makeLog(mode: Int) {
        file.writeText("before\n").assertSuccess()
        file.chmod(mode).assertSuccess()
    }

    @Test
    fun `a log only its owner may read stays so in every new file`() {
        if (!hasModes) return
        makeLog(OWNER_ONLY)
        val sink = sink()

        sink.log(times = 3)
        sink.close().assertSuccess()

        assertEquals(List(4) { "rw-------" }, listOf(file, rolled(1), rolled(2), rolled(3)).map(::mode))
    }

    @Test
    fun `a log others may read is followed by a file with the mode of any new one`() {
        if (!hasModes) return
        val plain = dir / "plain"
        FileSink(plain).run {
            log()
            close().assertSuccess()
        }
        makeLog(0b110_100_000)
        val sink = sink()

        sink.log()
        sink.close().assertSuccess()

        assertEquals(mode(plain), mode(file))
        assertEquals("rw-r-----", mode(rolled(1)))
    }

    @Test
    fun `a log another process moved is followed by a file only its owner may read too`() {
        if (!hasModes) return
        makeLog(OWNER_ONLY)
        val sink = sink(maxBytes = 10_000)
        sink.log()
        file.moveTo(dir / "taken").assertSuccess()

        time += FILE_CHECK_INTERVAL
        sink.log()
        sink.close().assertSuccess()

        assertEquals("rw-------", mode(file))
    }

    @Test
    fun `a file put in place of the log keeps its own mode`() {
        if (!hasModes) return
        makeLog(OWNER_ONLY)
        val sink = sink(maxBytes = 10_000)
        sink.log()
        file.delete().assertSuccess()
        makeLog(0b110_100_100)

        time += FILE_CHECK_INTERVAL
        sink.log()
        sink.close().assertSuccess()

        assertEquals("rw-r--r--", mode(file))
    }

    @Test
    fun `after a stop between the move and the new file the next start keeps the log to its owner`() {
        if (!hasModes) return
        makeLog(OWNER_ONLY)
        val stopped = sink()
        val failed = FileError.WriteFailed(file, SystemCause.NoSpace, null)
        var opens = 0
        val real = stopped.openFile
        stopped.openFile = { path, ownerOnly -> if (opens++ == 0) real(path, ownerOnly) else Err(failed) }
        stopped.log()
        stopped.close().assertSuccess()

        val sink = sink()
        sink.log()
        sink.close().assertSuccess()

        assertEquals("rw-------", mode(file))
        assertEquals(listOf("before", "hello"), rolled(1).messages())
    }

    @Test
    fun `a log another process moves just before it is opened stays with its owner`() {
        if (!hasModes) return
        makeLog(OWNER_ONLY)
        val sink = sink()
        val real = sink.rollCalls
        var looks = 0
        sink.rollCalls = object : RollCalls by real {
            override fun info(number: Int): Result<FileInfo, FileError> = real.info(number).also {
                if (looks++ == 0) file.moveTo(rolled(1)).assertSuccess()
            }
        }

        sink.log()
        sink.close().assertSuccess()

        assertEquals("rw-------", mode(file))
    }

    @Test
    fun `only the owner may open the lock file and also one that others could before`() {
        if (!hasModes) return
        for (isThere in listOf(false, true)) {
            if (isThere) lock.chmod(0b110_100_100).assertSuccess()
            val sink = sink()
            sink.log(times = 2)
            sink.close().assertSuccess()

            assertEquals("rw-------", mode(lock), "there before: $isThere")
        }
    }

    @Test
    fun `the lock file of a log others may write stays open to them`() {
        if (!hasModes) return
        makeLog(0b110_110_110)
        lock.writeText("").assertSuccess()
        lock.chmod(0b110_110_110).assertSuccess()
        val sink = sink()

        sink.log()
        sink.close().assertSuccess()

        assertEquals("rw-rw-rw-", mode(lock))
        assertEquals(listOf("before"), rolled(1).messages())
    }
}

private const val OWNER_ONLY = 0b110_000_000
