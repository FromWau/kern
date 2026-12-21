package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class WriterStreamedTest {
    private val dir = newTempDir()
    private val rootPath = (dir / "root").also { createDirectoriesRaw(it) }
    private val writer = rootPath.writer().assertSuccess()
    private val root = rootPath.realPath().assertSuccess()

    @AfterTest
    fun cleanUp() {
        writer.close()
        dir.deleteTree()
    }

    @Test
    fun `a streamed write through a writer lands whole by rename`() {
        (rootPath / "notes.txt").writeRaw("old content that is longer than the new one")

        val written = writer.writeStreamed("notes.txt") { out ->
            out.writeLine("first").assertSuccess()
            out.writeText("second").assertSuccess()
        }

        assertEquals(Ok(WriteWay.Renamed), written.way())
        assertEquals("first\nsecond", (rootPath / "notes.txt").readRaw())
        assertEquals(mapOf("notes.txt" to "first\nsecond"), rootPath.tree())
    }

    @Test
    fun `an inPlace streamed write through a writer lands in the file itself`() {
        (rootPath / "notes.txt").writeRaw("old content that is longer than the new one")

        val written = writer.writeStreamed("notes.txt", inPlace = true) { it.writeText("new").assertSuccess() }

        assertEquals(Ok(WriteWay.InPlace), written.way())
        assertEquals(mapOf("notes.txt" to "new"), rootPath.tree())
    }

    @Test
    fun `a throw out of fill through a writer places nothing and leaves no temp`() {
        (rootPath / "notes.txt").writeRaw("old")

        for (inPlace in listOf(false, true)) {
            assertFailsWith<IllegalStateException> {
                writer.writeStreamed("notes.txt", inPlace = inPlace) {
                    it.writeText("new").assertSuccess()
                    error("caller failed")
                }
            }
        }

        assertEquals(mapOf("notes.txt" to "old"), rootPath.tree())
    }

    @Test
    @OptIn(ExperimentalAtomicApi::class)
    fun `a root replaced before a streamed write begins is FolderReplaced as writeText answers`() {
        if (wasiRuntime != null) return println(NO_ROOT_HELD_UNDER_WASI)
        val moved = dir / "moved"
        // The old root goes, so a begin held in it fails; the new one has a file where the folder would go.
        testBeforeBegin.store {
            fileCalls.move(rootPath, moved)
            fileCalls.delete(moved, mustExist = true)
            createDirectoriesRaw(rootPath)
            (rootPath / "sub").writeRaw("a file")
        }
        val written = try {
            writer.writeStreamed("sub/notes.txt") { out -> out.writeText("new").assertSuccess() }
        } finally {
            testBeforeBegin.store(null)
        }

        assertEquals(Err(FileError.FolderReplaced(root)), written)
        assertEquals(mapOf("sub" to "a file"), rootPath.tree())
    }

    @Test
    @OptIn(ExperimentalAtomicApi::class)
    fun `an in-place write begun after the root was replaced never touches the new root`() {
        val moved = dir / "moved"
        testBeforeBegin.store {
            fileCalls.move(rootPath, moved)
            createDirectoriesRaw(rootPath)
            (rootPath / "notes.txt").writeRaw("theirs")
        }
        val written = try {
            writer.writeStreamed("notes.txt", inPlace = true) { out ->
                out.writeText("new").assertSuccess()
                assertEquals(mapOf("notes.txt" to "theirs"), rootPath.tree())
            }
        } finally {
            testBeforeBegin.store(null)
        }

        assertEquals(Err(FileError.FolderReplaced(root)), written)
        assertEquals(mapOf("notes.txt" to "theirs"), rootPath.tree())
    }

    @Test
    fun `a write whose file could not be put back answers RestoreFailed over a replaced root`() {
        val damaged = FileError.RestoreFailed(root / "notes.txt", SystemCause.Denied, null, backup = null)
        val other = FileError.WriteFailed(root / "notes.txt", SystemCause.NoSpace, null)
        fileCalls.move(rootPath, dir / "moved")
        createDirectoriesRaw(rootPath)

        assertEquals(damaged, writer.failedWrite(damaged))
        assertEquals(FileError.FolderReplaced(root), writer.failedWrite(other))
    }

    @Test
    fun `a root replaced while fill runs is FolderReplaced and places nothing`() {
        val moved = dir / "moved"
        var held = false

        val written = writer.writeStreamed("notes.txt") { out ->
            out.writeText("new").assertSuccess()
            held = !moveHeldFolder(rootPath, moved)
            if (!held) createDirectoriesRaw(rootPath)
        }

        if (held) return println(HELD_FOLDER_STAYS)
        assertEquals(Err(FileError.FolderReplaced(root)), written)
        // Reached by path, as on the JVM, the temp stays in the folder the root went to, as a leftover.
        assertEquals(emptyList(), moved.tree().keys.filterNot { it.endsWith(".tmp") })
        assertEquals(emptyMap(), rootPath.tree())
    }

    @Test
    fun `an inPlace write whose root is replaced while fill runs leaves the new root alone`() {
        for (existed in listOf(true, false)) {
            val name = "notes-$existed.txt"
            val moved = dir / "moved-$existed"
            val writer = rootPath.writer().assertSuccess()
            val root = rootPath.realPath().assertSuccess()
            if (existed) (rootPath / name).writeRaw("old")
            var held = false

            val written = writer.writeStreamed(name, inPlace = true) { out ->
                out.writeText("new").assertSuccess()
                held = !replaceRoot(moved, theirs = name)
            }
            writer.close()

            if (held) return println(HELD_FOLDER_STAYS)
            assertEquals(Err(FileError.FolderReplaced(root)), written, "existed $existed")
            assertEquals(mapOf(name to "theirs"), rootPath.tree(), "existed $existed")
            // Held open, the folder the root went to is put back; reached by path, the write stays in it as it was.
            if (existed) assertTrue("old" in moved.tree().values, "existed $existed")
            rootPath.deleteTree()
            createDirectoriesRaw(rootPath)
        }
    }

    @Test
    fun `a throw out of an inPlace fill after the root is replaced leaves the new root alone`() {
        (rootPath / "notes.txt").writeRaw("old")
        val moved = dir / "moved"
        var held = false

        assertFailsWith<IllegalStateException> {
            writer.writeStreamed("notes.txt", inPlace = true) { out ->
                out.writeText("new").assertSuccess()
                held = !replaceRoot(moved, theirs = "notes.txt")
                error("caller failed")
            }
        }

        if (held) return println(HELD_FOLDER_STAYS)
        assertEquals(mapOf("notes.txt" to "theirs"), rootPath.tree())
        assertTrue("old" in moved.tree().values)
    }

    @Test
    fun `a throw out of an inPlace fill puts the file back when its root is refused but still the same folder`() {
        if (!chmodHere) return println(NO_CHMOD)
        val folder = rootPath / "p"
        val private = writer.privateWriter("p").assertSuccess()
        (folder / "notes.txt").writeRaw("old")

        assertFailsWith<IllegalStateException> {
            private.writeStreamed("notes.txt", inPlace = true) { out ->
                out.writeText("new").assertSuccess()
                folder.chmod(0b111_101_101).assertSuccess()
                error("caller failed")
            }
        }
        private.close()

        assertEquals(mapOf("notes.txt" to "old"), folder.tree())
    }

    @Test
    fun `a throw out of an inPlace fill puts the file in a folder below the root back`() {
        val sub = rootPath / "sub"
        createDirectoriesRaw(sub)
        (sub / "notes.txt").writeRaw("old")

        assertFailsWith<IllegalStateException> {
            writer.writeStreamed("sub/notes.txt", inPlace = true) { out ->
                out.writeText("new").assertSuccess()
                error("caller failed")
            }
        }

        assertEquals(mapOf("notes.txt" to "old"), sub.tree())
    }

    @Test
    fun `a throw out of an inPlace fill after its folder is replaced leaves the new folder alone`() {
        for (existed in listOf(true, false)) {
            val sub = rootPath / "sub-$existed"
            createDirectoriesRaw(sub)
            if (existed) (sub / "notes.txt").writeRaw("old")
            var held = false

            assertFailsWith<IllegalStateException> {
                writer.writeStreamed("sub-$existed/notes.txt", inPlace = true) { out ->
                    out.writeText("new").assertSuccess()
                    held = !moveHeldFolder(sub, rootPath / "moved-$existed")
                    if (!held) {
                        createDirectoriesRaw(sub)
                        (sub / "notes.txt").writeRaw("theirs")
                    }
                    error("caller failed")
                }
            }

            if (held) return println(HELD_FOLDER_STAYS)
            assertEquals(mapOf("notes.txt" to "theirs"), sub.tree(), "existed $existed")
        }
    }

    @Test
    fun `a private root others may read once fill returns is Refused and places nothing`() {
        if (!hasPermissions()) return println("skipped: only POSIX modes let others read a folder")
        val folder = rootPath / "p"
        val private = writer.privateWriter("p").assertSuccess()
        (folder / "notes.txt").writeRaw("old")

        val written = private.writeStreamed("notes.txt") { out ->
            out.writeText("new").assertSuccess()
            folder.chmod(0b111_101_101).assertSuccess()
        }
        private.close()

        val refused = assertIs<FileError.Refused>(assertIs<Err<FileError>>(written).error)
        assertEquals(RefusedBecause.OthersMayRead, refused.why)
        assertEquals(mapOf("notes.txt" to "old"), folder.tree())
    }

    /**
     * Moves the root to [moved] and makes a new one in its place, holding a file [theirs] of someone else's; false
     * where [moveHeldFolder] is.
     */
    private fun replaceRoot(
        moved: Path,
        theirs: String,
    ): Boolean {
        if (!moveHeldFolder(rootPath, moved)) return false
        createDirectoriesRaw(rootPath)
        (rootPath / theirs).writeRaw("theirs")
        return true
    }

    @Test
    fun `a FileOut handed out by the writer of a stage names the placed path once its block ended`() {
        if (!locksHere) return println(NO_LOCKS)
        var kept: FileOut? = null
        var late: Any? = null

        writer.createDirectoryAtomically("pkg") { stage ->
            stage.writeStreamed("lib/f") { kept = it }.assertSuccess()
            late = assertNotNull(kept).write("late".encodeToByteArray())
        }.assertSuccess()

        assertEquals(Err(FileError.Closed(root / "pkg" / "lib" / "f")), late)
        assertEquals(mapOf("pkg" to "dir", "pkg/lib" to "dir", "pkg/lib/f" to ""), rootPath.tree())
    }

    @Test
    fun `a FileOut used after its block is Closed`() {
        var kept: FileOut? = null

        writer.writeStreamed("f") { kept = it }.assertSuccess()

        assertEquals(Err(FileError.Closed(root / "f")), assertNotNull(kept).write("late".encodeToByteArray()))
    }
}

/**
 * Moves the folder [from], which holds a handle open, to [to] and answers true; on Windows, which refuses to rename
 * such a folder, checks that the move is refused as [SystemCause.Denied] and answers false.
 */
internal fun moveHeldFolder(
    from: Path,
    to: Path,
): Boolean {
    if (testHostOs != HostOs.Windows) {
        fileCalls.move(from, to)
        return true
    }
    val refused = assertFailsWith<OsCallFailure> { fileCalls.move(from, to) }
    assertEquals(SystemCause.Denied, refused.ioCause)
    return false
}

/** Why a test that renames a folder holding an open handle checks nothing more on Windows. */
internal const val HELD_FOLDER_STAYS = "skipped: Windows refuses to rename a folder holding an open handle"
