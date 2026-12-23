package com.fromwau.kern.logger.file

import com.fromwau.kern.fs.AppendFile
import com.fromwau.kern.fs.AppendState
import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.delete
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.moveTo
import com.fromwau.kern.fs.openAppend
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.logger.Flushed
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.logger.SinkError
import com.fromwau.kern.logger.SinkFailure
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.map
import com.fromwau.kern.test.support.becomesTrue
import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.io
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.io.files.SystemFileSystem

class FileSinkFailuresTest {
    private val dir = scratchDir()
    private val file = Path(dir, "app.log")
    private val batch = listOf("first", "second", "third").map { entry.copy(message = it) }
    private val taken = Path(dir, "taken")
    private val noSpace = FileError.WriteFailed(file, SystemCause.NoSpace, null)
    private val denied = FileError.WriteFailed(file, SystemCause.Denied, null)

    @AfterTest
    fun cleanup() = dir.deleteRecursively().assertSuccess()

    /** A sink whose first append puts only the first [written] bytes in and answers [FileError.PartlyWritten]. */
    private fun cutShortOnce(written: Int): FileSink = CutShortOnce(written).sink

    /**
     * A sink whose first append once [armed] puts only the first [written] bytes in and answers
     * [FileError.PartlyWritten], and whose file state cannot be looked up after that while [lookupFails].
     */
    private inner class CutShortOnce(
        written: Int,
        onFailure: SinkFailure = SinkFailure.Retry(),
        timeSource: TimeSource = TimeSource.Monotonic,
    ) {
        var armed = true
        var lookupFails = false
        var opens = 0
        private var cut = false

        val sink = testFileSink(file, onFailure = onFailure, timeSource = timeSource) { path ->
            opens++
            path.openAppend().map { opened ->
                object : AppendFile by opened {
                    override fun append(bytes: ByteArray): EmptyResult<FileError> {
                        if (!armed || cut) return opened.append(bytes)
                        cut = true
                        val _ = opened.append(bytes.copyOf(written))
                        return Err(FileError.PartlyWritten(path, written.toLong(), SystemCause.NoSpace, errno = 28))
                    }

                    override fun state(): Result<AppendState, FileError> =
                        if (cut && lookupFails) Err(FileError.Inaccessible(path, SystemCause.Denied, null)) else opened.state()
                }
            }
        }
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
    fun `a batch retried after another logger wrote to the shared sink still leaves out the lines its cut wrote`() {
        val sink = cutShortOnce(written = lineBytes(dir, batch[0]) + 5)

        val _ = sink.writeBatch(batch, SinkConfig())
        val other = sink.writeBatch(listOf(entry.copy(message = "other")), SinkConfig())
        val retried = sink.writeBatch(batch, SinkConfig())
        val _ = sink.close()

        assertEquals(listOf(Ok(Unit), Ok(Unit)), listOf(other, retried))
        assertEquals(listOf("first", "second", "other", "third"), file.messages())
    }

    @Test
    fun `a batch retried after a cut whose file state cannot be looked up finishes the cut line in the same file`() {
        val cutShort = CutShortOnce(written = lineBytes(dir, batch[0]) + 5).apply { lookupFails = true }

        val _ = cutShort.sink.writeBatch(batch, SinkConfig())
        val retried = cutShort.sink.writeBatch(batch, SinkConfig())
        val _ = cutShort.sink.close()

        assertEquals(Ok(Unit), retried)
        assertEquals(listOf("first", "second", "third"), file.messages())
        assertEquals(1, cutShort.opens)
    }

    @Test
    fun `a cut kept through a failed lookup is written whole into the new file once a lookup sees the move`() {
        val cutShort = CutShortOnce(written = lineBytes(dir, batch[0]) + 5).apply { lookupFails = true }
        val rotated = Path(dir, "app.log.1")

        val _ = cutShort.sink.writeBatch(batch, SinkConfig())
        SystemFileSystem.atomicMove(file.io, rotated.io)
        cutShort.lookupFails = false
        val retried = cutShort.sink.writeBatch(batch, SinkConfig())
        val _ = cutShort.sink.close()

        assertEquals(Ok(Unit), retried)
        assertEquals(listOf("second", "third"), file.messages())
    }

    @Test
    fun `a cut whose file state cannot be looked up counts no kept line as dropped`() {
        // A frozen clock, so the kept line is not let go of after a quiet spell before the cut.
        val cutShort = CutShortOnce(written = 5, SinkFailure.Retry(10.milliseconds), TestTimeSource()).apply {
            armed = false
            lookupFails = true
        }
        val logger = testLogger()
        try {
            val installed = logger.addOrFail(cutShort.sink)
            logger.tag("app").i { "kept" }
            assertEquals(Ok(Flushed.FullyWritten), logger.flush())
            cutShort.armed = true
            logger.tag("app").i { "cut" }
            // The first flush gives up at the cut; the second waits for the retry.
            val _ = logger.flush()
            assertEquals(Ok(Flushed.FullyWritten), logger.flush())

            assertEquals(0, installed.health.value.dropped)
            assertEquals(listOf("kept", "cut"), file.messages())
        } finally {
            val _ = logger.close()
        }
    }

    @Test
    fun `a batch of more than a thousand lines retried after a cut late in it puts each line in the file once`() {
        // Messages of one length, so every line takes the same bytes.
        val many = (1000 until 2100).map { entry.copy(message = "line $it") }
        val sink = cutShortOnce(written = lineBytes(dir, many[0]) * 1050 + 5)

        val _ = sink.writeBatch(many, SinkConfig())
        val retried = sink.writeBatch(many, SinkConfig())
        val _ = sink.close()

        assertEquals(Ok(Unit), retried)
        assertEquals(many.map { it.message }, file.messages())
    }

    @Test
    fun `a cut batch the logger drops leaves none of its entries remembered by the sink`() = runTest {
        val cutShort = CutShortOnce(written = 5, SinkFailure.Drop())
        val logger = testLogger()
        try {
            val installed = logger.addOrFail(cutShort.sink)
            logger.tag("app").i { "cut" }
            val _ = logger.flush()

            assertEquals(1, installed.health.value.dropped)
            // The logger tells the sink it gave the batch up only after settling it, which is what flush waits for.
            val forgotten = becomesTrue(5.seconds) { cutShort.sink.landedCount == 0 }
            assertTrue(forgotten, "landed: ${cutShort.sink.landedCount}")
        } finally {
            val _ = logger.close()
        }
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
        SystemFileSystem.atomicMove(file.io, rotated.io)
        val retried = sink.writeBatch(batch, SinkConfig())
        val _ = sink.close()

        val first = rotated.lines().first()
        assertEquals(Ok(Unit), retried)
        assertEquals(listOf("second", "third").map { first.replace("first", it) }, file.lines())
    }

    @Test
    fun `a close after the file was moved between a cut and the close starts no new file`() {
        val sink = cutShortOnce(written = lineBytes(dir, batch[0]) + 5)
        val rotated = Path(dir, "app.log.1")

        val _ = sink.writeBatch(batch, SinkConfig())
        SystemFileSystem.atomicMove(file.io, rotated.io)
        val closed = sink.close()

        assertEquals(Ok(Unit), closed)
        assertFalse(SystemFileSystem.exists(file.io), "a new file was started at the path")
    }

    @Test
    fun `a close that finds the file of a cut line in place just before it is moved ends the line there`() {
        val written = lineBytes(dir, batch[0]) + 5
        val rotated = Path(dir, "app.log.1")
        var cut = false
        var closing = false
        var movedAway = false
        val sink = testFileSink(file) { path ->
            path.openAppend().map { opened ->
                object : AppendFile by opened {
                    override fun append(bytes: ByteArray): EmptyResult<FileError> {
                        if (cut) return opened.append(bytes)
                        cut = true
                        val _ = opened.append(bytes.copyOf(written))
                        return Err(FileError.PartlyWritten(path, written.toLong(), SystemCause.NoSpace, errno = 28))
                    }

                    // The close looks once, then logrotate moves the file before anything else happens.
                    override fun state(): Result<AppendState, FileError> = opened.state().also {
                        if (closing && !movedAway) {
                            SystemFileSystem.atomicMove(file.io, rotated.io)
                            movedAway = true
                        }
                    }
                }
            }
        }

        val _ = sink.writeBatch(batch, SinkConfig())
        closing = true
        val closed = sink.close()

        assertEquals(Ok(Unit), closed)
        assertFalse(SystemFileSystem.exists(file.io), "a new file was started at the path")
        assertEquals(listOf("first", "second"), rotated.messages())
        assertTrue(rotated.readRaw().endsWith("\n"))
    }

    @Test
    fun `givenUp returns while another write holds the sink and the entries are forgotten once it is free`() = runTest {
        val cut = lineBytes(dir, batch[0]) + 5
        val appends = atomic(0)
        val blocking = atomic(false)
        val released = atomic(false)
        val sink = testFileSink(file) { path ->
            path.openAppend().map { opened ->
                object : AppendFile by opened {
                    override fun append(bytes: ByteArray): EmptyResult<FileError> {
                        when (appends.getAndIncrement()) {
                            0 -> {
                                val _ = opened.append(bytes.copyOf(cut))
                                return Err(FileError.PartlyWritten(path, cut.toLong(), SystemCause.NoSpace, errno = 28))
                            }
                            1 -> {
                                // Another logger sharing the sink, stuck in its append, as on a hung network file.
                                blocking.value = true
                                while (!released.value) continue
                            }
                        }
                        return opened.append(bytes)
                    }
                }
            }
        }
        val _ = sink.writeBatch(batch, SinkConfig())
        assertEquals(2, sink.landedCount)

        val stuck = async(Dispatchers.Default) { sink.writeBatch(listOf(entry.copy(message = "other")), SinkConfig()) }
        eventually { blocking.value }
        val gaveUp = async(Dispatchers.Default) { sink.givenUp(batch) }
        val returned = becomesTrue(1.seconds) { gaveUp.isCompleted }
        released.value = true
        val _ = stuck.await()
        gaveUp.await()

        sink.givenUp(emptyList())

        assertTrue(returned, "givenUp waited for the write holding the sink")
        assertEquals(0, sink.forgetsWaiting, "a givenUp on the free sink left earlier entries waiting")
        assertEquals(0, sink.landedCount)
        val _ = sink.close()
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
    fun `a clock that throws as the file is opened costs that write alone`() {
        var throws = true
        val clock = object : TimeSource {
            override fun markNow(): TimeMark {
                if (throws) throw IllegalStateException("no memory")
                return TimeSource.Monotonic.markNow()
            }
        }
        val sink = testFileSink(file, timeSource = clock)

        val _ = assertFailsWith<IllegalStateException> { sink.write(entry.copy(message = "one"), SinkConfig()) }
        throws = false
        val next = sink.write(entry.copy(message = "two"), SinkConfig())
        val _ = sink.close()

        assertEquals(Ok(Unit), next)
        assertEquals(listOf("two"), file.messages())
    }

    @Test
    fun `a close whose sync or close the system refuses fails with that error`() {
        val sink = testFileSink(file) { path -> path.openAppend().map { FinishRefused(it, noSpace) } }

        val _ = sink.write(entry, SinkConfig())
        val closed = sink.close()

        assertEquals(Err(SinkError.Dropped(noSpace)), closed)
    }

    /** A sink whose log was moved while another user's process makes the new one, its opens [refused] until then. */
    private fun movedSink(
        time: TestTimeSource,
        refused: () -> FileError?,
    ): FileSink {
        val sink = testFileSink(file, timeSource = time) { path -> refused()?.let { Err(it) } ?: path.openAppend() }
        sink.write(entry.copy(message = "one"), SinkConfig()).assertSuccess()
        file.moveTo(taken).assertSuccess()
        file.openAppend().assertSuccess().close()
        time += FILE_CHECK_INTERVAL
        return sink
    }

    @Test
    fun `a new log this user may not open yet leaves the lines in the moved one`() {
        val time = TestTimeSource()
        var opens = 0
        val sink = movedSink(time) { if (opens++ in 1..2) denied else null }

        for (message in listOf("two", "three", "four")) {
            sink.write(entry.copy(message = message), SinkConfig()).assertSuccess()
            // Not looked at again before the next look at the path is due.
            sink.write(entry.copy(message = message), SinkConfig()).assertSuccess()
            time += FILE_CHECK_INTERVAL
        }
        sink.close().assertSuccess()

        assertEquals(listOf("one", "two", "two", "three", "three"), taken.messages())
        assertEquals(listOf("four", "four"), file.messages())
        assertEquals(4, opens)
    }

    @Test
    fun `a new log this user may never open fails the writes with why however rarely one is logged`() {
        for (pause in listOf(FILE_CHECK_INTERVAL, 1.minutes)) {
            val time = TestTimeSource()
            var opens = 0
            val sink = movedSink(time) { if (opens++ > 0) denied else null }

            val writes = List(12) {
                sink.write(entry.copy(message = "two"), SinkConfig()).also { time += pause }
            }
            val _ = sink.close()

            assertEquals(List(10) { Ok(Unit) } + List(2) { Err(SinkError.Dropped(denied)) }, writes, "$pause")
            assertEquals(listOf("one") + List(10) { "two" }, taken.messages())
            taken.delete().assertSuccess()
            file.delete().assertSuccess()
        }
    }

    @Test
    fun `a new log this user may not open yet is waited for again after a quiet spell`() {
        val time = TestTimeSource()
        var opens = 0
        val sink = movedSink(time) { if (opens++ in 1..2) denied else null }

        sink.write(entry.copy(message = "two"), SinkConfig()).assertSuccess()
        time += 1.minutes
        sink.write(entry.copy(message = "three"), SinkConfig()).assertSuccess()
        time += FILE_CHECK_INTERVAL
        sink.write(entry.copy(message = "four"), SinkConfig()).assertSuccess()
        sink.close().assertSuccess()

        assertEquals(listOf("one", "two", "three"), taken.messages())
        assertEquals(listOf("four"), file.messages())
    }

    @Test
    fun `a new log that cannot be made for another reason fails the write at once`() {
        val time = TestTimeSource()
        var opens = 0
        val sink = movedSink(time) { if (opens++ == 1) noSpace else null }

        val writes = List(2) { sink.write(entry.copy(message = "two"), SinkConfig()) }
        sink.close().assertSuccess()

        assertEquals(listOf(Err(SinkError.Dropped(noSpace)), Ok(Unit)), writes)
        assertEquals(listOf("two"), file.messages())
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
