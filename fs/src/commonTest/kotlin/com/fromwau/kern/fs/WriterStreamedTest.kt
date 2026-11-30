package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

class WriterStreamedTest {
    private val dir = newTempDir()
    private val rootPath = (dir / "root").also { createDirectoriesRaw(it) }
    private val writer = rootPath.writer().assertSuccess()
    private val root = rootPath.realPath().assertSuccess()

    @AfterTest
    fun cleanUp() {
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
    fun `a root replaced while fill runs is FolderReplaced and places nothing`() {
        val moved = dir / "moved"

        val written = writer.writeStreamed("notes.txt") { out ->
            out.writeText("new").assertSuccess()
            SystemFileSystem.atomicMove(rootPath, moved)
            createDirectoriesRaw(rootPath)
        }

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

            val written = writer.writeStreamed(name, inPlace = true) { out ->
                out.writeText("new").assertSuccess()
                replaceRoot(moved, theirs = name)
            }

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

        assertFailsWith<IllegalStateException> {
            writer.writeStreamed("notes.txt", inPlace = true) { out ->
                out.writeText("new").assertSuccess()
                replaceRoot(moved, theirs = "notes.txt")
                error("caller failed")
            }
        }

        assertEquals(mapOf("notes.txt" to "theirs"), rootPath.tree())
        assertTrue("old" in moved.tree().values)
    }

    @Test
    fun `a throw out of an inPlace fill puts the file back when its root is refused but still the same folder`() {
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

        assertEquals(mapOf("notes.txt" to "old"), folder.tree())
    }

    /** Moves the root to [moved] and makes a new one in its place, holding a file [theirs] of someone else's. */
    private fun replaceRoot(
        moved: Path,
        theirs: String,
    ) {
        SystemFileSystem.atomicMove(rootPath, moved)
        createDirectoriesRaw(rootPath)
        (rootPath / theirs).writeRaw("theirs")
    }

    @Test
    fun `a FileOut a stage's writer handed out names the placed path once its block ended`() {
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
