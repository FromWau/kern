package com.fromwau.kern.logger.file

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.FileInfo
import com.fromwau.kern.fs.Writer
import com.fromwau.kern.fs.createDirectories
import com.fromwau.kern.fs.createSymlink
import com.fromwau.kern.fs.delete
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.isSymlink
import com.fromwau.kern.fs.moveTo
import com.fromwau.kern.fs.permissions
import com.fromwau.kern.fs.privateWriter
import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.fs.writer
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.logger.LogSink
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.TestTimeSource

/** Who may read a log and its lock once a [FileSink] on its path has rolled it. */
class PathRollingPermissionsTest : FileRollingPermissionsContract() {
    override fun calls(): LogCalls = file.logCalls()
}

/** The same for a [FileSink] below a shared [Writer]. */
class WriterRollingPermissionsTest : FileRollingPermissionsContract() {
    private val writer = dir.writer().assertSuccess()

    @AfterTest
    fun closeWriter() = writer.close()

    override fun calls(): LogCalls = writer.logCalls("app.log")

    @Test
    fun `below a private writer a new file is for its owner alone whatever the last one was given`() {
        if (!hasModes) return
        dir.chmod(0b111_000_000).assertSuccess()
        val secrets = dir.privateWriter().assertSuccess()
        val sink = FileSink(secrets, "app.log", rolling = Rolling(maxBytes = 1, keep = 3))
        sink.log()
        file.chmod(0b110_100_100).assertSuccess()

        sink.log()
        sink.close().assertSuccess()
        secrets.close()

        assertEquals(listOf("rw-------", "rw-r--r--"), listOf(file, Path(dir, "app.log.1")).map(::mode))
    }

    @Test
    fun `a link put in place of the log is replaced by a file only its owner may read`() {
        if (!hasModes) return
        val other = dir / "other"
        other.writeText("theirs\n").assertSuccess()
        other.chmod(0b110_100_100).assertSuccess()
        makeLog(OWNER_ONLY)
        val sink = sink(maxBytes = 10_000)
        sink.log()
        file.delete().assertSuccess()
        file.createSymlink(other).assertSuccess()

        time += FILE_CHECK_INTERVAL
        sink.log()
        sink.close().assertSuccess()

        assertEquals(Ok(false), file.isSymlink())
        assertEquals("rw-------", mode(file))
        assertEquals(listOf("theirs"), other.messages())
    }
}

/** What holds for the modes of a rolled log however the sink reaches it. */
abstract class FileRollingPermissionsContract {
    protected val dir = scratchDir()
    protected val file = Path(dir, "app.log")
    private val lock = Path(dir, ".app.log.lock")
    protected val time = TestTimeSource()

    // Windows native has no permission bits.
    protected val hasModes = dir.permissions().assertSuccess() != null

    @AfterTest
    fun cleanUp() = dir.deleteRecursively().assertSuccess()

    private fun rolled(number: Int): Path = Path(dir, "app.log.$number")

    /** The bits [Permissions] shows as [mode]. */
    private fun bits(mode: String): Int = mode.fold(0) { bits, right -> bits * 2 + if (right == '-') 0 else 1 }

    protected fun mode(path: Path): String = path.permissions().assertSuccess().toString()

    /** A sink that by default rolls before every entry but the first of an empty file. */
    internal fun sink(maxBytes: Long = 1, calls: LogCalls = calls()): FileAppender =
        fileSink(Rolling(maxBytes, keep = 3), calls)

    /** A sink on [file]. */
    private fun fileSink(rolling: Rolling?, calls: LogCalls = calls()): FileAppender =
        testFileSink(file, timeSource = time, rolling = rolling, calls = calls)

    /** How the sink reaches [file]. */
    internal abstract fun calls(): LogCalls

    protected fun LogSink.log(times: Int = 1) =
        repeat(times) { write(entry, SinkConfig()).assertSuccess() }

    protected fun makeLog(mode: Int) {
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
    fun `each new file has the mode of the one it follows with and without rolling`() {
        if (!hasModes) return
        val gone = mapOf<String, () -> Unit>(
            "moved" to { file.moveTo(dir / "taken").assertSuccess() },
            "deleted" to { file.delete().assertSuccess() },
        )
        for (mode in listOf("rw-------", "rw-r-----", "rw-rw-r--", "rw-rw-rw-")) {
            for (rolling in listOf(null, Rolling(maxBytes = 10_000, keep = 3))) {
                for ((val how = key, val goes = value) in gone) {
                    makeLog(bits(mode))
                    val sink = fileSink(rolling)
                    sink.log()
                    goes()
                    time += FILE_CHECK_INTERVAL
                    sink.log()
                    sink.close().assertSuccess()

                    assertEquals(mode, mode(file), "$how with $rolling")
                }
            }
            makeLog(bits(mode))
            val rolls = sink()
            rolls.log(times = 2)
            rolls.close().assertSuccess()

            assertEquals(List(3) { mode }, listOf(file, rolled(1), rolled(2)).map(::mode))
        }
    }

    @Test
    fun `a log deleted while the sink was closed is followed by a file with its mode`() {
        if (!hasModes) return
        makeLog(OWNER_ONLY)
        val sink = fileSink(rolling = null)
        sink.log()
        sink.close().assertSuccess()
        file.delete().assertSuccess()

        sink.log()
        sink.close().assertSuccess()

        assertEquals("rw-------", mode(file))
    }

    @Test
    fun `a rolled log this user may not open is followed by a file only its owner may read`() {
        if (!hasModes) return
        makeLog(0b110_100_100)
        file.moveTo(rolled(1)).assertSuccess()
        val real = calls()
        val refusing = object : RollCalls by real.roll {
            override fun openRolled() = Err(FileError.WriteFailed(rolled(1), SystemCause.Denied, null))
        }
        val sink = sink(calls = real.copy(roll = refusing))

        sink.log()
        sink.close().assertSuccess()

        assertEquals(listOf("rw-------", "rw-r--r--"), listOf(file, rolled(1)).map(::mode))
    }

    @Test
    fun `a file others may read is made for its owner alone first`() {
        if (!hasModes) return
        makeLog(0b110_100_000)
        val real = calls()
        val opened = mutableListOf<String>()
        val noting = real.copy(open = { path, privately -> real.open(path, privately).also { opened += mode(file) } })
        val sink = fileSink(rolling = null, noting)
        sink.log()
        file.delete().assertSuccess()
        time += FILE_CHECK_INTERVAL

        sink.log()
        sink.close().assertSuccess()

        assertEquals(listOf("rw-r-----", "rw-------"), opened)
        assertEquals("rw-r-----", mode(file))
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
    fun `after a stop between the move and the new file the next start makes that with the mode of the moved one`() {
        if (!hasModes) return
        for (mode in listOf("rw-------", "rw-r-----")) {
            makeLog(bits(mode))
            val failed = FileError.WriteFailed(file, SystemCause.NoSpace, null)
            var opens = 0
            val real = calls()
            val stopping = real.copy(
                open = { path, privately -> if (opens++ == 0) real.open(path, privately) else Err(failed) },
            )
            val stopped = sink(calls = stopping)
            stopped.log()
            stopped.close().assertSuccess()

            val sink = sink()
            sink.log()
            sink.close().assertSuccess()

            assertEquals(mode, mode(file))
            assertEquals(listOf("before", "hello"), rolled(1).messages())
        }
    }

    @Test
    fun `a folder where the rolled log would be does not decide the mode of the first log`() {
        if (!hasModes) return
        sink().run {
            log()
            close().assertSuccess()
        }
        val usual = mode(file)
        file.delete().assertSuccess()
        rolled(1).createDirectories().assertSuccess()
        rolled(1).chmod(0b111_000_000).assertSuccess()

        sink().run {
            log()
            close().assertSuccess()
        }

        assertEquals(usual, mode(file))
    }

    @Test
    fun `a log another process moves just before it is opened stays with its owner`() {
        if (!hasModes) return
        makeLog(OWNER_ONLY)
        val real = calls()
        var looks = 0
        val moving = object : RollCalls by real.roll {
            override fun info(number: Int): Result<FileInfo, FileError> = real.roll.info(number).also {
                if (looks++ == 0) file.moveTo(rolled(1)).assertSuccess()
            }
        }
        val sink = sink(calls = real.copy(roll = moving))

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
