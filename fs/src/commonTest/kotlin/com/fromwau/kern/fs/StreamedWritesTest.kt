package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.hardLinkTo
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.io.Buffer
import kotlinx.io.IOException
import kotlinx.io.RawSink

class StreamedWritesTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    private fun names(folder: Path = dir): Set<String> = fileCalls
        .list(folder)
        .map { it.nameOrEmpty().toString() }
        .toSet()

    @Test
    fun `a streamed write lands whole by rename on a new and an existing file`() {
        for (mode in listOf(WriteMode.Atomic, WriteMode.Replace, WriteMode.Auto)) {
            for (existing in listOf(false, true)) {
                val file = dir / "$mode-$existing.txt"
                if (existing) file.writeRaw("old content that is longer than the new one")

                val written = file.writeStreamed(mode) { out ->
                    out.writeLine("first").assertSuccess()
                    out.writeText("second").assertSuccess()
                }

                assertEquals(Ok(WriteWay.Renamed), written.way(), "$mode $existing")
                assertEquals("first\nsecond", file.readRaw(), "$mode $existing")
            }
        }
        assertEquals(6, names().size)
    }

    @Test
    fun `an InPlace streamed write lands in the file itself and leaves nothing beside it`() {
        val file = (dir / "a.txt").writeRaw("old content that is longer than the new one")

        val written = file.writeStreamed(WriteMode.InPlace) { it.writeText("new").assertSuccess() }

        assertEquals(Ok(WriteWay.InPlace), written.way())
        assertEquals("new", file.readRaw())
        assertEquals(setOf("a.txt"), names())
    }

    @Test
    fun `a throw out of fill places nothing and leaves no temp`() {
        for (mode in listOf(WriteMode.Auto, WriteMode.InPlace)) {
            val file = (dir / "$mode.txt").writeRaw("old")

            val thrown = assertFailsWith<IllegalStateException> {
                file.writeStreamed(mode) {
                    it.writeText("new").assertSuccess()
                    error("caller failed")
                }
            }

            assertEquals("caller failed", thrown.message)
            assertEquals("old", file.readRaw(), "$mode")
        }
        assertEquals(setOf("Auto.txt", "InPlace.txt"), names())
    }

    @Test
    fun `a throw out of fill for a new file leaves nothing at all`() {
        for (mode in listOf(WriteMode.Auto, WriteMode.InPlace)) {
            assertFailsWith<IllegalStateException> {
                (dir / "new.txt").writeStreamed(mode) {
                    it.writeText("new").assertSuccess()
                    error("caller failed")
                }
            }
        }
        assertEquals(emptySet(), names())
    }

    /** Writes [file] and returns out of the write halfway, as a caller's `return` inside fill does. */
    private fun writeAndLeave(
        file: Path,
        mode: WriteMode,
    ): String {
        val _ = file.writeStreamed(mode) {
            it.writeText("new").assertSuccess()
            return "left"
        }
        return "finished"
    }

    @Test
    fun `a return out of fill places nothing and leaves no temp`() {
        for (mode in listOf(WriteMode.Auto, WriteMode.InPlace)) {
            val file = (dir / "$mode.txt").writeRaw("old")

            assertEquals("left", writeAndLeave(file, mode))

            assertEquals("old", file.readRaw(), "$mode")
        }
        assertEquals(setOf("Auto.txt", "InPlace.txt"), names())
    }

    @Test
    fun `a FileOut used after its block is Closed`() {
        val file = dir / "a.txt"
        var kept: FileOut? = null

        file.writeStreamed { kept = it }.assertSuccess()

        assertEquals(Err(FileError.Closed(file)), assertNotNull(kept).write("late".encodeToByteArray()))
        assertEquals("", file.readRaw())
    }

    @Test
    fun `an Auto streamed write onto a hard linked file goes in place and the other name sees it`() {
        val file = (dir / "a.txt").writeRaw("old")
        val other = dir / "b.txt"
        if (!other.hardLinkedTo(file)) return

        val written = file.writeStreamed { it.writeText("new").assertSuccess() }

        assertEquals(Ok(WriteWay.InPlace), written.way())
        assertEquals("new", other.readRaw())
        assertEquals(setOf("a.txt", "b.txt"), names())
    }

    @Test
    fun `an Atomic streamed write refuses a hard linked file before fill runs`() {
        val file = (dir / "a.txt").writeRaw("old")
        if (!(dir / "b.txt").hardLinkedTo(file)) return
        var ran = false

        val written = file.writeStreamed(WriteMode.Atomic) { ran = true }

        assertEquals(Err(FileError.AtomicRefused(file, AtomicRefusal.OtherHardLinks)), written)
        assertFalse(ran)
        assertEquals("old", file.readRaw())
    }

    @Test
    fun `a streamed write whose temp was deleted while fill runs is WriteFailed and places nothing`() {
        val file = (dir / "a.txt").writeRaw("old")

        val written = file.writeStreamed(WriteMode.Replace) { out ->
            out.writeText("new").assertSuccess()
            val temp = fileCalls.list(dir).single { it.nameOrEmpty().endsWithText(".tmp") }
            if (heldFilesStayPut) temp.delete().assertHeldFileRefused() else fileCalls.delete(temp, mustExist = true)
        }

        if (heldFilesStayPut) {
            written.assertSuccess()
            assertEquals("new", file.readRaw())
            return assertEquals(setOf("a.txt"), names())
        }
        assertIs<FailedAt.Temp>(written.assertError<FileError.WriteFailed>().at)
        assertEquals("old", file.readRaw())
        assertEquals(setOf("a.txt"), names())
    }

    @Test
    fun `a write by rename whose temp cannot be synced is WriteFailed at the temp and places nothing`() {
        val file = (dir / "a.txt").writeRaw("old")
        val plan = planThrough(file, UnsyncedFolder(PathFolder(dir)))

        val written = StreamedWrite(plan.beginByRename(existed = true).assertSuccess()).fillAndFinish({ out ->
            out.write("new".encodeToByteArray()).assertSuccess()
        }) { it.finish() }

        assertIs<FailedAt.Temp>(written.assertError<FileError.WriteFailed>().at)
        assertEquals("old", file.readRaw())
        assertEquals(setOf("a.txt"), names())
    }

    @Test
    fun `a failed write by rename is sticky and the call answers it with nothing placed`() {
        val file = (dir / "a.txt").writeRaw("old")
        val plan = failingPlan(file)
        val errors = mutableListOf<Any>()

        val written = StreamedWrite(plan.beginByRename(existed = true).assertSuccess()).fillAndFinish({ out ->
            errors += out.write(ByteArray(LARGER_THAN_A_BUFFER))
            errors += out.write("more".encodeToByteArray())
        }) { it.finish() }

        val failure = written.assertError<FileError.WriteFailed>()
        assertIs<FailedAt.Temp>(failure.at)
        assertEquals(listOf<Any>(Err(failure), Err(failure)), errors)
        assertEquals("old", file.readRaw())
        assertEquals(setOf("a.txt"), names())
    }

    @Test
    fun `a failed write in place restores the backup and the call answers it`() {
        val file = (dir / "a.txt").writeRaw("old")
        val plan = failingPlan(file)
        var first: Any? = null

        val written = StreamedWrite(plan.beginInPlace(existed = true).assertSuccess()).fillAndFinish({ out ->
            first = out.write(ByteArray(LARGER_THAN_A_BUFFER))
        }) { it.finish() }

        assertEquals(first, written)
        written.assertError<FileError.WriteFailed>()
        assertEquals("old", file.readRaw())
        assertEquals(setOf("a.txt"), names())
    }

    @Test
    fun `a temp whose sink cannot be opened answers WriteFailed and leaves nothing beside the file`() {
        val file = (dir / "a.txt").writeRaw("old")
        val plan = planThrough(file, HeldSinks(PathFolder(dir)) { throw IOException("no handle left") })

        val begun = plan.beginByRename(existed = true)

        assertIs<FailedAt.Temp>(begun.assertError<FileError.WriteFailed>().at)
        assertEquals("old", file.readRaw())
        assertEquals(setOf("a.txt"), names())
    }

    @Test
    fun `an abandoned write by rename closes the sink on its temp`() {
        val file = (dir / "a.txt").writeRaw("old")
        var closed = false
        val plan = planThrough(
            file,
            HeldSinks(PathFolder(dir)) { held ->
                object : RawSink by held.sink() {
                    override fun close() {
                        closed = true
                    }
                }
            },
        )

        assertNull(plan.beginByRename(existed = true).assertSuccess().abandon())

        assertTrue(closed)
        assertEquals("old", file.readRaw())
        assertEquals(setOf("a.txt"), names())
    }

    @Test
    fun `an abandoned write in place that cannot be put back answers RestoreFailed naming the backup`() {
        val file = (dir / "a.txt").writeRaw("old")
        val write = StreamedWrite(unrestorable(file).beginInPlace(existed = true).assertSuccess())

        val failure = assertIs<FileError.RestoreFailed>(write.abandon())

        val backup = assertNotNull(failure.backup)
        assertEquals("old", backup.readRaw())
        assertEquals(setOf("a.txt", backup.nameOrEmpty().toString()), names())
    }

    @Test
    fun `a throw out of fill in place that cannot be put back carries the restore failure as suppressed`() {
        val file = (dir / "a.txt").writeRaw("old")
        val write = StreamedWrite(unrestorable(file).beginInPlace(existed = true).assertSuccess())

        val thrown = assertFailsWith<IllegalStateException> {
            write.fillAndFinish({ error("caller failed") }) { it.finish() }
        }

        assertEquals("device full", assertIs<IOException>(thrown.suppressedExceptions.single()).message)
    }

    /** A plan writing [file] in place through a folder where putting its backup back fails. */
    private fun unrestorable(file: Path): WritePlan = planThrough(file, Unrestorable(PathFolder(dir)))

    /** A plan writing [file] through a folder whose first file written to fails, as a full disk would. */
    private fun failingPlan(file: Path): WritePlan = planThrough(file, FailingFolder(PathFolder(dir)))

    private fun planThrough(
        file: Path,
        folder: WriteFolder,
    ): WritePlan = WritePlan(
        path = file,
        folder = folder,
        name = file.nameOrEmpty(),
        mode = WriteMode.Replace,
        ownerOnly = false,
        keptPermissions = null,
        executable = false,
        modified = null,
    )
}

/** More than the buffer a write fills before it goes to the file, so a write that big reaches the file at once. */
private const val LARGER_THAN_A_BUFFER = 64 * 1024

/** A folder that opens one sink, the file a write goes into, and fails every later open, as a full disk would. */
private class Unrestorable(private val folder: WriteFolder) : WriteFolder by folder {
    private var opened = false

    override fun openSink(
        name: OsString,
        append: Boolean,
        permissions: Int?,
        newMode: Int,
    ): FileSink {
        if (opened) throw IOException("device full")
        opened = true
        return folder.openSink(name, append, permissions, newMode)
    }
}

/** A folder whose held files hand out the sink [sinkOf] makes for each. */
private class HeldSinks(
    private val folder: WriteFolder,
    private val sinkOf: (HeldFile) -> RawSink,
) : WriteFolder by folder {
    override fun createHeldFile(
        name: OsString,
        permissions: Int?,
        newMode: Int,
    ): HeldFile {
        val held = folder.createHeldFile(name, permissions, newMode)
        return object : HeldFile by held {
            override fun sink(): RawSink = sinkOf(held)
        }
    }
}

/** A folder whose held files fail to sync, as a disk that cannot flush them would. */
private class UnsyncedFolder(private val folder: WriteFolder) : WriteFolder by folder {
    override fun createHeldFile(
        name: OsString,
        permissions: Int?,
        newMode: Int,
    ): HeldFile {
        val held = folder.createHeldFile(name, permissions, newMode)
        return object : HeldFile by held {
            override fun sync(): Unit = throw IOException("device lost")
        }
    }
}

/** A folder whose sinks fail the first write that reaches one of them, and work again after. */
private class FailingFolder(private val folder: WriteFolder) : WriteFolder by folder {
    private var failed = false

    private fun fail() {
        if (failed) return
        failed = true
        throw IOException("device full")
    }

    override fun createHeldFile(
        name: OsString,
        permissions: Int?,
        newMode: Int,
    ): HeldFile {
        val held = folder.createHeldFile(name, permissions, newMode)
        return object : HeldFile by held {
            override fun sink(): RawSink = failing(held.sink())
        }
    }

    override fun openSink(
        name: OsString,
        append: Boolean,
        permissions: Int?,
        newMode: Int,
    ): FileSink {
        val sink = folder.openSink(name, append, permissions, newMode)
        return object : FileSink by sink {
            override fun write(
                source: Buffer,
                byteCount: Long,
            ) {
                fail()
                sink.write(source, byteCount)
            }
        }
    }

    private fun failing(sink: RawSink): RawSink = object : RawSink by sink {
        override fun write(
            source: Buffer,
            byteCount: Long,
        ) {
            fail()
            sink.write(source, byteCount)
        }
    }
}
