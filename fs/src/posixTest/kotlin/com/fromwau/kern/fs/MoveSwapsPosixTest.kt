package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** A folder swapped for a file after moveTo looked at it, which rename(2) refuses and java.nio cannot. */
class MoveSwapsPosixTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `a file put at a folder named with a trailing separator before the rename is not moved`() {
        val folder = dir / "x"
        createDirectoriesRaw(folder)
        val named = Path("$folder/")

        val moved = named.moveWith(dir / "y") { from, to ->
            fileCalls.move(folder, dir / "aside")
            val _ = folder.writeRaw("text")
            fileCalls.move(from, to)
        }

        assertEquals(Err(FileError.NotFound(named)), moved)
        assertEquals("text", folder.readRaw())
    }
}
