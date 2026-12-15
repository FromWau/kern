package com.fromwau.kern.fs

import com.fromwau.kern.path.Flavour
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.hostFlavour
import com.fromwau.kern.result.Err
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PathsTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `a bare name has no folder to make`() {
        assertNull(Path("notes.txt").folderOrNull())
        assertEquals(Path("."), Path("notes.txt").folderOrDot())
        assertNull(Path("").folderOrNull())
        assertNull(Path("/").folderOrNull())
        assertEquals(Path("a"), Path("a/notes.txt").folderOrNull())
    }

    @Test
    fun `a trailing separator on a file is NotFound`() {
        // TrailingSeparatorMingwTest pins mingw; the JVM on a Windows host is not pinned.
        if (hostFlavour == Flavour.Windows) return
        val file = (dir / "a.txt").writeRaw("text")

        assertEquals(Err(FileError.NotFound(Path("$file/"))), Path("$file/").readText())
    }

    @Test
    fun `a write to a file with a trailing separator is NotFound and leaves the file`() {
        if (hostFlavour == Flavour.Windows) return
        val file = (dir / "a.txt").writeRaw("text")

        assertEquals(Err(FileError.NotFound(Path("$file/"))), Path("$file/").writeText("new"))
        assertEquals("text", file.readRaw())
    }

    @Test
    fun `a write to a missing name with a trailing separator is NotFound and makes nothing`() {
        if (hostFlavour == Flavour.Windows) return
        val missing = Path("${dir / "new"}/")

        assertEquals(Err(FileError.NotFound(missing)), missing.writeText("new"))
        assertEquals(emptyList(), fileCalls.list(dir))
    }
}
