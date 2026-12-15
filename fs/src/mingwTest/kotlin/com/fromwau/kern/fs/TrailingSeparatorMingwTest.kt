package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class TrailingSeparatorMingwTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `a read of a file named with a trailing backslash is NotFound and leaves the file`() {
        // Windows refuses the name as invalid, MS-FSA 2.1.5.1; kern answers what POSIX answers for ENOTDIR.
        val file = (dir / "a.txt").writeRaw("text")
        val named = Path("$file\\")

        assertEquals(Err(FileError.NotFound(named)), named.readText())
        assertEquals("text", file.readRaw())
    }

    @Test
    fun `a write to a file named with a trailing backslash is NotFound and leaves the file`() {
        val file = (dir / "a.txt").writeRaw("text")
        val named = Path("$file\\")

        assertEquals(Err(FileError.NotFound(named)), named.writeText("new"))
        assertEquals("text", file.readRaw())
    }
}
