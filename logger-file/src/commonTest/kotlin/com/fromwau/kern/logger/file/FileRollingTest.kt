package com.fromwau.kern.logger.file

import com.fromwau.kern.fs.AppendFile
import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.FileLock
import com.fromwau.kern.fs.WriteMode
import com.fromwau.kern.fs.createDirectories
import com.fromwau.kern.fs.createSymlink
import com.fromwau.kern.fs.delete
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.exists
import com.fromwau.kern.fs.isSymlink
import com.fromwau.kern.fs.moveTo
import com.fromwau.kern.fs.openAppend
import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.fs.tryLock
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.fs.writer
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.effectiveUserId
import com.fromwau.kern.logger.BatchSink
import com.fromwau.kern.logger.ConfigError
import com.fromwau.kern.logger.ConfiguredSink
import com.fromwau.kern.logger.LogEntry
import com.fromwau.kern.logger.LogSink
import com.fromwau.kern.logger.LoggerReport
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.logger.SinkError
import com.fromwau.kern.logger.SinkHealth
import com.fromwau.kern.logger.test.RecordingSink
import com.fromwau.kern.logger.withRenderingReportsTo
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.result.map
import com.fromwau.kern.result.onSuccess
import com.fromwau.kern.terminal.escapeControls
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource
import kotlin.time.TimeSource

/** A [FileSink] that starts a new file by itself once the log is as large as its [Rolling] allows. */
class FileRollingTest {
    private val dir = scratchDir()
    private val file = Path(dir, "app.log")
    private val lock = Path(dir, ".app.log.lock")
    private val time = TestTimeSource()
    private val reports = mutableListOf<String>()

    /** The bytes of one line written here, whose messages all have three characters. */
    private val line = lineBytes(dir, numbered(0))
    private val failed = FileError.WriteFailed(file, SystemCause.Denied, null)

    @AfterTest
    fun cleanUp() = dir.deleteRecursively().assertSuccess()

    private fun numbered(number: Int): LogEntry = entry.copy(message = number.toString().padStart(3, '0'))

    private fun rolled(number: Int): Path = Path(dir, "app.log.$number")

    /** The messages in each file, the log first, then the numbered ones up to the first that is missing. */
    private fun messages(): List<List<Int>> =
        (listOf(file) + (1..20).map(::rolled))
            .takeWhile { it.exists() }
            .map { log -> log.messages().map { it.toInt() } }

    private fun BatchSink.log(vararg numbers: Int): EmptyResult<SinkError> =
        withRenderingReportsTo({ reports += it }) { writeBatch(numbers.map(::numbered), SinkConfig()) }

    /** A sink for [lines] lines a file, on a clock that stands still. */
    private fun sink(
        lines: Int = 2,
        keep: Int = 3,
        calls: LogCalls = file.logCalls(),
        openFile: ((Path) -> Result<AppendFile, FileError>)? = null,
    ): FileAppender {
        val rolling = Rolling(maxBytes = lines * line.toLong(), keep)
        return testFileSink(file, timeSource = time, rolling = rolling, calls = calls, openFile = openFile)
    }

    /** Lets each move of a roll pass [onMove] first, which may answer a failure in its place. */
    private fun onMoves(onMove: (from: Int, to: Int) -> FileError?): LogCalls = rollingBy { real ->
        object : RollCalls by real {
            override fun files(): Result<NumberedFiles, FileError> = real.files().map { files ->
                object : NumberedFiles by files {
                    override fun move(
                        from: Int,
                        to: Int,
                    ): EmptyResult<FileError> = onMove(from, to)?.let { Err(it) } ?: files.move(from, to)
                }
            }
        }
    }

    /** The calls on the log with those of a roll replaced by what [replace] makes of the real ones. */
    private fun rollingBy(replace: (real: RollCalls) -> RollCalls): LogCalls =
        file.logCalls().let { it.copy(roll = replace(it.roll)) }

    @Test
    fun `a full file is moved to number 1 and the oldest past keep is replaced`() {
        val sink = sink(lines = 2, keep = 2)

        for (number in 1..9) sink.log(number).assertSuccess()
        sink.close().assertSuccess()

        assertEquals(listOf(listOf(9), listOf(7, 8), listOf(5, 6)), messages())
        assertEquals(emptyList(), reports)
    }

    @Test
    fun `a log below a writer rolls below that writer`() {
        val writer = dir.writer().assertSuccess()
        val sink = FileSink(writer, "logs/app.log", rolling = Rolling(maxBytes = 2L * line, keep = 2))

        for (number in 1..5) sink.log(number).assertSuccess()
        sink.close().assertSuccess()
        writer.close()

        val logs = dir / "logs"
        assertEquals(
            listOf(listOf("005"), listOf("003", "004"), listOf("001", "002")),
            listOf("app.log", "app.log.1", "app.log.2").map { (logs / it).messages() },
        )
    }

    @Test
    fun `without rolling one file takes everything`() {
        val sink = FileSink(file)

        for (number in 1..9) sink.log(number).assertSuccess()
        sink.close().assertSuccess()

        assertEquals(listOf((1..9).toList()), messages())
    }

    @Test
    fun `a batch past the limit goes into as many files as it needs`() {
        val sink = sink(lines = 3)

        sink.log(1, 2).assertSuccess()
        sink.log(3, 4, 5, 6, 7, 8).assertSuccess()
        sink.close().assertSuccess()

        assertEquals(listOf(listOf(7, 8), listOf(4, 5, 6), listOf(1, 2, 3)), messages())
    }

    @Test
    fun `an entry larger than a file may be gets one of its own`() {
        val sink = testFileSink(file, timeSource = time, rolling = Rolling(maxBytes = line - 1L, keep = 3))

        sink.log(1, 2).assertSuccess()
        sink.log(3).assertSuccess()
        sink.close().assertSuccess()

        assertEquals(listOf(listOf(3), listOf(2), listOf(1)), messages())
    }

    @Test
    fun `a file that is too large at the start is moved before the first entry`() {
        val before = sink(lines = 100)
        before.log(1, 2, 3, 4, 5).assertSuccess()
        before.close().assertSuccess()

        val sink = sink(lines = 2)
        sink.log(6).assertSuccess()
        sink.close().assertSuccess()

        assertEquals(listOf(listOf(6), listOf(1, 2, 3, 4, 5)), messages())
    }

    @Test
    fun `a limit or a number of files below 1 is refused by configure and never rolls`() {
        val problems = mapOf(
            Rolling(maxBytes = 0, keep = 1) to "rolling needs a maxBytes of at least 1, was 0",
            Rolling(maxBytes = 1, keep = 0) to "rolling needs to keep at least 1 file, was 0",
        )
        for ((val rolling = key, val problem = value) in problems) {
            val sink = FileSink(file, name = "file", rolling = rolling)
            val logger = testLogger()
            for (configured in listOf(sink, RecordingSink(sink), object : LogSink by sink {})) {
                assertEquals(
                    Err(ConfigError.Invalid("file", problem)),
                    logger.configure { it.copy(sinks = listOf(ConfiguredSink(configured))) },
                )
            }
            logger.close().assertSuccess()
            sink.log(1, 2).assertSuccess()
            sink.close().assertSuccess()
        }

        assertEquals(listOf(listOf(1, 2, 1, 2)), messages())
    }

    @Test
    fun `a stop between any two moves loses no file and the next roll goes on`() {
        class Stopped : RuntimeException()
        for (movesDone in 0..2) {
            for (log in listOf(file) + (1..3).map(::rolled)) if (log.exists()) log.delete().assertSuccess()
            val sink = sink(lines = 1, keep = 3)
            sink.log(1, 2, 3).assertSuccess()
            sink.close().assertSuccess()
            var moves = 0
            val stopping = onMoves { _, _ -> if (moves++ == movesDone) throw Stopped() else null }
            val stopped = sink(lines = 1, keep = 3, calls = stopping)
            try {
                val _ = stopped.log(4)
            } catch (_: Stopped) {
            }

            val after = sink(lines = 1, keep = 3)
            after.log(5).assertSuccess()
            after.close().assertSuccess()

            assertEquals(listOf(listOf(5), listOf(3), listOf(2), listOf(1)), messages(), "stopped after $movesDone")
        }
    }

    @Test
    fun `a roll that fails writes on to the file and is reported once and tried once a second`() {
        var tries = 0
        var fails = true
        val calls = onMoves { _, _ ->
            tries++
            failed.takeIf { fails }
        }
        val sink = sink(lines = 1, calls = calls)

        sink.log(1).assertSuccess()
        for (number in 2..5) sink.log(number).assertSuccess()
        assertEquals(1, tries)
        time += ROLL_RETRY_INTERVAL
        for (number in 6..7) sink.log(number).assertSuccess()
        assertEquals(2, tries)
        assertEquals(listOf(listOf(1, 2, 3, 4, 5, 6, 7)), messages())
        assertEquals(
            listOf("kern.logger: a sink $NOT_ROLLED: $failed"),
            reports,
        )

        fails = false
        time += ROLL_RETRY_INTERVAL
        sink.log(8).assertSuccess()
        fails = true
        sink.log(9).assertSuccess()
        sink.close().assertSuccess()

        assertEquals(listOf(listOf(8, 9), listOf(1, 2, 3, 4, 5, 6, 7)), messages())
        assertEquals(2, reports.size)
    }

    @Test
    fun `in a logger a failed roll is reported under the name of the sink and fails no entry`() {
        val logger = testLogger()
        logger.configure { it.copy(onReport = { report -> reports += report.text }) }.assertSuccess()
        val sink = testFileSink(
            file,
            name = "file",
            rolling = Rolling(maxBytes = line.toLong(), keep = 1),
            calls = onMoves { _, _ -> failed },
        )
        val installed = logger.addOrFail(sink)

        for (number in 1..3) logger.tag("app").i { "00$number" }
        assertEquals(Ok(Unit), logger.close())

        assertEquals(listOf(listOf(1, 2, 3)), messages())
        assertEquals(SinkHealth(), installed.health.value)
        assertEquals(
            listOf("kern.logger: sink \"file\" $NOT_ROLLED: ${"$failed".escapeControls()}"),
            reports,
        )
    }

    @Test
    fun `a failed roll reaches onReport with its error`() {
        val taken = mutableListOf<LoggerReport>()
        val logger = testLogger()
        val _ = logger.configure { it.copy(onReport = { report -> taken += report }) }
        val sink = testFileSink(
            file,
            name = "file",
            rolling = Rolling(maxBytes = line.toLong(), keep = 1),
            calls = onMoves { _, _ -> failed },
        )
        val _ = logger.addOrFail(sink)

        for (number in 1..3) logger.tag("app").i { "00$number" }
        assertEquals(Ok(Unit), logger.close())

        // Escaped as standard error gets it, the backslashes of a Windows path included.
        val text = "kern.logger: sink \"file\" $NOT_ROLLED: ${"$failed".escapeControls()}"
        assertEquals<List<LoggerReport>>(listOf(LoggerReport.SinkTrouble("file", failed, text)), taken)
    }

    @Test
    fun `failed rolls replace at most one old file`() {
        val before = sink(lines = 1, keep = 3)
        before.log(1, 2, 3, 4).assertSuccess()
        before.close().assertSuccess()
        val sink = sink(lines = 1, keep = 3, calls = onMoves { from, _ -> failed.takeIf { from == 0 } })

        for (number in 5..8) {
            sink.log(number).assertSuccess()
            time += ROLL_RETRY_INTERVAL
        }
        sink.close().assertSuccess()

        assertEquals(listOf(4, 5, 6, 7, 8), file.messages().map { it.toInt() })
        assertFalse(rolled(1).exists())
        assertEquals(listOf("003", "002"), listOf(2, 3).flatMap { rolled(it).messages() })
    }

    @Test
    fun `in a folder that may not be written to the file grows on`() {
        if ((effectiveUserId ?: 0L) == 0L) return println("skipped: this user may write everywhere")
        val sink = sink(lines = 1)
        sink.log(1).assertSuccess()
        dir.chmod(0b101_000_000).assertSuccess()
        try {
            sink.log(2).assertSuccess()
            sink.log(3).assertSuccess()
        } finally {
            dir.chmod(0b111_000_000).assertSuccess()
        }
        assertEquals(listOf(listOf(1, 2, 3)), messages())
        assertEquals(1, reports.size)

        time += ROLL_RETRY_INTERVAL
        sink.log(4).assertSuccess()
        sink.close().assertSuccess()

        assertEquals(listOf(listOf(4), listOf(1, 2, 3)), messages())
    }

    @Test
    fun `a moved file is written on until a new one can be opened`() {
        var opens = 0
        val sink = sink(lines = 1) { path -> if (++opens in 2..3) Err(failed) else path.openAppend() }

        sink.log(1).assertSuccess()
        sink.log(2, 3).assertSuccess()
        time += ROLL_RETRY_INTERVAL
        sink.log(4).assertSuccess()
        sink.log(5).assertSuccess()
        assertEquals(3, opens)
        assertFalse(file.exists())
        assertEquals(listOf("001", "002", "003", "004", "005"), rolled(1).messages())

        time += ROLL_RETRY_INTERVAL
        sink.log(6).assertSuccess()
        sink.close().assertSuccess()

        assertEquals(listOf(listOf(6), listOf(1, 2, 3, 4, 5)), messages())
        assertEquals(1, reports.size)
    }

    @Test
    fun `a new log another user is making as this sink rolls is waited for without a report`() {
        var opens = 0
        val sink = sink(lines = 1) { path ->
            if (opens++ != 1) return@sink path.openAppend()
            path.openAppend().assertSuccess().close()
            Err(failed)
        }
        sink.log(1).assertSuccess()

        sink.log(2).assertSuccess()
        time += FILE_CHECK_INTERVAL
        sink.log(3).assertSuccess()
        sink.close().assertSuccess()

        assertEquals(listOf(listOf(3), listOf(1, 2)), messages())
        assertEquals(emptyList(), reports)
    }

    @Test
    fun `a moved file that is deleted before a new one can be opened loses no line of the last look`() {
        var fails = false
        val sink = sink(lines = 1) { path -> if (fails) Err(failed) else path.openAppend() }
        sink.log(1).assertSuccess()
        fails = true
        sink.log(2).assertSuccess()
        time += FILE_CHECK_INTERVAL
        sink.log(3).assertSuccess()
        rolled(1).delete().assertSuccess()

        time += FILE_CHECK_INTERVAL
        assertEquals(Err(SinkError.Dropped(failed)), sink.log(4))
        fails = false
        sink.log(4).assertSuccess()
        sink.close().assertSuccess()

        // The second line was seen in a file that still had a name, so it went with that file.
        assertEquals(listOf(listOf(3, 4)), messages())
    }

    @Test
    fun `an error the full file tells only as it is closed fails the write`() {
        var fails = true
        val sink = sink(lines = 1) { path ->
            path.openAppend().map { opened ->
                object : AppendFile by opened {
                    override fun finish(): EmptyResult<FileError> {
                        opened.finish().assertSuccess()
                        return if (fails) Err(failed) else Ok(Unit)
                    }
                }
            }
        }
        sink.log(1).assertSuccess()

        assertEquals(Err(SinkError.Dropped(failed)), sink.log(2))
        fails = false
        sink.log(2).assertSuccess()
        sink.close().assertSuccess()

        assertEquals(listOf(listOf(2), listOf(1)), messages())
    }

    @Test
    fun `a batch that fails in its second file is retried without the lines of its first`() {
        var fails = true
        val sink = sink(lines = 2) { path ->
            path.openAppend().map { opened ->
                object : AppendFile by opened {
                    override fun append(bytes: ByteArray): EmptyResult<FileError> =
                        if (fails && rolled(1).exists()) Err(failed) else opened.append(bytes)
                }
            }
        }
        val batch = (1..4).map(::numbered)

        assertEquals(Err(SinkError.Dropped(failed)), sink.writeBatch(batch, SinkConfig()))
        fails = false
        sink.writeBatch(batch, SinkConfig()).assertSuccess()
        sink.close().assertSuccess()

        assertEquals(listOf(listOf(3, 4), listOf(1, 2)), messages())
        assertEquals(0, sink.landedCount)
    }

    @Test
    fun `a line cut short is finished in its file before that is moved`() {
        var cuts = true
        val sink = sink(lines = 2) { path ->
            path.openAppend().map { opened ->
                object : AppendFile by opened {
                    override fun append(bytes: ByteArray): EmptyResult<FileError> {
                        if (!cuts || !rolled(1).exists() && bytes.size < 2 * line) return opened.append(bytes)
                        cuts = false
                        val written = bytes.size - 5
                        opened.append(bytes.copyOf(written)).assertSuccess()
                        return Err(FileError.PartlyWritten(path, written.toLong(), SystemCause.NoSpace, errno = null))
                    }
                }
            }
        }
        val batch = (1..3).map(::numbered)

        assertTrue(sink.writeBatch(batch, SinkConfig()) is Result.Error)
        sink.writeBatch(batch, SinkConfig()).assertSuccess()
        sink.log(4).assertSuccess()
        sink.close().assertSuccess()

        // The third goes with the rest of the second, as a write takes at least one line.
        assertEquals(listOf(listOf(4), listOf(1, 2, 3)), messages())
    }

    @Test
    fun `a file another tool moved is left to it and the new one is not moved`() {
        val sink = sink(lines = 2)
        sink.log(1, 2).assertSuccess()
        file.moveTo(dir / "taken").assertSuccess()
        file.writeText("theirs\n").assertSuccess()

        sink.log(3).assertSuccess()
        sink.close().assertSuccess()

        assertFalse(rolled(1).exists())
        assertEquals(listOf("theirs", "003"), file.messages())
        assertEquals(listOf("001", "002"), (dir / "taken").messages())
    }

    @Test
    fun `a file another tool emptied is not moved`() {
        val sink = sink(lines = 2)
        sink.log(1, 2).assertSuccess()
        file.writeText("", mode = WriteMode.InPlace).assertSuccess()

        sink.log(3).assertSuccess()
        sink.close().assertSuccess()

        assertEquals(listOf(listOf(3)), messages())
    }

    @Test
    fun `when the new file is deleted only its own lines are written again`() {
        val sink = sink(lines = 1)
        sink.log(1, 2).assertSuccess()
        file.delete().assertSuccess()

        time += FILE_CHECK_INTERVAL
        sink.log(3).assertSuccess()
        sink.close().assertSuccess()

        assertEquals(listOf(listOf(2, 3), listOf(1)), messages())
    }

    @Test
    fun `lines written again count towards the limit`() {
        val sink = sink(lines = 3)
        sink.log(1, 2).assertSuccess()
        file.delete().assertSuccess()

        time += FILE_CHECK_INTERVAL
        sink.log(3, 4, 5).assertSuccess()
        sink.close().assertSuccess()

        assertEquals(listOf(listOf(4, 5), listOf(1, 2, 3)), messages())
    }

    @Test
    fun `what another process appended counts once the path is looked at again`() {
        val sink = sink(lines = 3)
        sink.log(1).assertSuccess()
        val other = FileSink(file)
        other.log(2, 3).assertSuccess()
        other.close().assertSuccess()

        time += FILE_CHECK_INTERVAL
        sink.log(4).assertSuccess()
        sink.close().assertSuccess()

        assertEquals(listOf(listOf(4), listOf(1, 2, 3)), messages())
    }

    @Test
    fun `while another holds the lock of the log the roll waits without a report`() {
        val sink = sink(lines = 1)
        sink.log(1).assertSuccess()
        lock.tryLock().assertSuccess().use {
            sink.log(2).assertSuccess()
        }
        sink.log(3).assertSuccess()
        assertEquals(listOf(listOf(1, 2, 3)), messages())

        time += FILE_CHECK_INTERVAL
        sink.log(4).assertSuccess()
        sink.close().assertSuccess()

        assertEquals(listOf(listOf(4), listOf(1, 2, 3)), messages())
        assertEquals(emptyList(), reports)
    }

    @Test
    fun `a lock found held again after a quiet spell is waited for without a report`() {
        val sink = sink(lines = 1)
        sink.log(1).assertSuccess()
        lock.tryLock().assertSuccess().use { sink.log(2).assertSuccess() }
        time += 1.minutes
        lock.tryLock().assertSuccess().use { sink.log(3).assertSuccess() }

        time += FILE_CHECK_INTERVAL
        sink.log(4).assertSuccess()
        sink.close().assertSuccess()

        assertEquals(listOf(listOf(4), listOf(1, 2, 3)), messages())
        assertEquals(emptyList(), reports)
    }

    @Test
    fun `a lock that could not be taken for another reason leaves the wait for a held one whole`() {
        var refused = true
        val calls = rollingBy { real ->
            object : RollCalls by real {
                override fun files(): Result<NumberedFiles, FileError> = real.files().map { files ->
                    object : NumberedFiles by files {
                        override fun tryLock(): Result<FileLock, FileError> =
                            if (refused) Err(failed) else files.tryLock()
                    }
                }
            }
        }
        val sink = sink(lines = 1, calls = calls)
        sink.log(1, 2).assertSuccess()
        refused = false
        time += ROLL_RETRY_INTERVAL
        lock.tryLock().assertSuccess().use { sink.log(3).assertSuccess() }

        time += FILE_CHECK_INTERVAL
        sink.log(4).assertSuccess()
        sink.close().assertSuccess()

        assertEquals(listOf(listOf(4), listOf(1, 2, 3)), messages())
    }

    @Test
    fun `a lock held for longer than a roll takes is reported once`() {
        val sink = sink(lines = 1)
        sink.log(1).assertSuccess()
        lock.tryLock().assertSuccess().use {
            for (number in 2..30) {
                sink.log(number).assertSuccess()
                time += FILE_CHECK_INTERVAL
            }
        }
        assertTrue("LockBusy" in reports.single(), reports.single())

        time += ROLL_RETRY_INTERVAL
        sink.log(31).assertSuccess()
        sink.close().assertSuccess()

        assertEquals(listOf(listOf(31), (1..30).toList()), messages())
    }

    @Test
    fun `a log another process has just moved is opened anew without a wait or a report`() {
        val calls = rollingBy { real ->
            object : RollCalls by real {
                override fun files(): Result<NumberedFiles, FileError> {
                    file.moveTo(rolled(1)).assertSuccess()
                    return real.files()
                }
            }
        }
        val sink = sink(lines = 1, calls = calls)

        sink.log(1, 2).assertSuccess()
        sink.close().assertSuccess()

        assertEquals(listOf(listOf(2), listOf(1)), messages())
        assertEquals(emptyList(), reports)
    }

    @Test
    fun `a lock found held for one file is not waited for as long with the next`() {
        val sink = sink(lines = 1)
        sink.log(1).assertSuccess()
        lock.tryLock().assertSuccess().use { sink.log(2).assertSuccess() }
        file.moveTo(dir / "taken").assertSuccess()
        time += FILE_CHECK_INTERVAL
        sink.log(3).assertSuccess()

        time += ROLL_RETRY_INTERVAL
        lock.tryLock().assertSuccess().use { sink.log(4).assertSuccess() }
        sink.close().assertSuccess()

        assertEquals(listOf(listOf(3, 4)), messages())
        assertEquals(emptyList(), reports)
    }

    @Test
    fun `the lock is held until the new file is made`() {
        val taken = mutableListOf<Result<*, FileError>>()
        val sink = sink(lines = 1) { path ->
            taken += (dir / ".app.log.lock").tryLock().onSuccess { it.close() }
            path.openAppend()
        }

        sink.log(1, 2).assertSuccess()
        sink.close().assertSuccess()

        assertEquals(listOf(false, true), taken.map { it.errorOrNull() is FileError.LockBusy })
    }

    @Test
    fun `a link planted at a number is moved as a link and what it leads to stays as it is`() {
        val victim = dir / "victim"
        victim.writeText("kept").assertSuccess()
        rolled(1).createSymlink(Path("victim")).assertSuccess()
        val sink = sink(lines = 1, keep = 1)

        sink.log(1, 2).assertSuccess()
        sink.close().assertSuccess()

        assertEquals(listOf(listOf(2), listOf(1)), messages())
        assertEquals(Ok(false), rolled(1).isSymlink())
        assertEquals("kept", victim.readRaw())
    }

    @Test
    fun `a folder at a number is left alone and stops the roll`() {
        rolled(1).createDirectories().assertSuccess()
        val sink = sink(lines = 1)

        sink.log(1, 2, 3).assertSuccess()
        sink.close().assertSuccess()

        assertEquals(listOf("001", "002", "003"), file.messages())
        assertFalse(rolled(2).exists())
        assertTrue("NotRegularFile" in reports.single(), reports.single())
    }

    @Test
    fun `behind a link the numbered files lie beside the log itself and the link stays`() {
        (dir / "disk").createDirectories().assertSuccess()
        file.createSymlink(Path("disk/real.log")).assertSuccess()
        val sink = sink(lines = 1)

        sink.log(1, 2).assertSuccess()
        sink.close().assertSuccess()

        assertEquals(Ok(true), file.isSymlink())
        assertEquals(listOf("002"), (dir / "disk/real.log").messages())
        assertEquals(listOf("001"), (dir / "disk/real.log.1").messages())
        assertFalse(rolled(1).exists())
    }

    @Test
    fun `two sinks on one file roll it together and lose nothing`() {
        val sinks = List(2) {
            testFileSink(file, timeSource = TimeSource.Monotonic, rolling = Rolling(maxBytes = 2L * line, keep = 20))
        }

        for (number in 1..20) sinks[number % 2].log(number).assertSuccess()
        sinks.forEach { it.close().assertSuccess() }

        assertEquals((1..20).toList(), messages().flatten().sorted())
        assertEquals(emptyList(), reports)
    }
}

private const val NOT_ROLLED = "could not roll its file, so it writes on to it and tries again later"
