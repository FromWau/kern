package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

private const val NO_SEPARATOR_IN_RENAMES = "skipped: a rename is given no trailing separator on Windows and WASI"

/** A folder swapped for a file after moveTo looked at it, which rename(2) refuses at a name ending in a separator. */
class MoveSwapsTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    /** Moves the folder this names aside and puts a file in its place. */
    private fun Path.swapForFile() {
        fileCalls.move(this, dir / "aside")
        val _ = writeRaw("text")
    }

    @Test
    fun `a file put at a folder named with a trailing separator before the rename is not moved`() {
        if (underWasi || testHostOs == HostOs.Windows) return println(NO_SEPARATOR_IN_RENAMES)
        val folder = dir / "x"
        createDirectoriesRaw(folder)
        val named = Path("$folder/")

        val moved = named.moveWith(dir / "y") { from, to ->
            folder.swapForFile()
            fileCalls.move(from, to)
        }

        assertEquals(Err(FileError.NotFound(named)), moved)
        assertEquals("text", folder.readRaw())
    }

    @Test
    fun `a file put at the source is not moved to a target named with a trailing separator`() {
        if (underWasi || testHostOs == HostOs.Windows) return println(NO_SEPARATOR_IN_RENAMES)
        val folder = dir / "x"
        createDirectoriesRaw(folder)
        val target = Path("${dir / "y"}/")

        val moved = folder.moveWith(target) { from, to ->
            folder.swapForFile()
            fileCalls.move(from, to)
        }

        val refused = moved.assertError<FileError.WriteFailed>()
        assertEquals(target, refused.path)
        assertEquals(SystemCause.NotFound, refused.cause)
        assertEquals("text", folder.readRaw())
    }

    @Test
    fun `a folder named with a trailing separator moves to a free name and not over a full folder`() {
        val folder = dir / "x"
        createDirectoriesRaw(folder)
        (folder / "a.txt").writeRaw("a")
        createDirectoriesRaw(dir / "full")
        (dir / "full" / "b.txt").writeRaw("b")

        val full = Path("${dir / "full"}/")
        assertEquals(full, Path("$folder/").moveTo(full).assertError<FileError.WriteFailed>().path)
        Path("$folder/").moveTo(Path("${dir / "y"}/")).assertSuccess()
        assertEquals("a", (dir / "y" / "a.txt").readRaw())
    }

    @Test
    fun `a folder named with a trailing separator replaces an empty folder`() {
        if (underWasi || testHostOs == HostOs.Windows) return println(NO_SEPARATOR_IN_RENAMES)
        val folder = dir / "x"
        createDirectoriesRaw(folder)
        (folder / "a.txt").writeRaw("a")
        createDirectoriesRaw(dir / "empty")

        Path("$folder/").moveTo(Path("${dir / "empty"}/")).assertSuccess()

        assertEquals("a", (dir / "empty" / "a.txt").readRaw())
    }
}
