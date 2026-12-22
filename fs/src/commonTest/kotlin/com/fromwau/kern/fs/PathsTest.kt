package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Flavour
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.hostFlavour
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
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

    @Test
    fun `the leftovers of a file named with a trailing separator are NotFound`() {
        if (hostFlavour == Flavour.Windows) return
        val file = (dir / "a.txt").writeRaw("text")
        (dir / ".a.txt.$A_WRITE_ID.tmp").writeRaw("half")

        assertEquals(Err(FileError.NotFound(slashed(file))), slashed(file).leftovers())
    }

    @Test
    fun `the leftovers of a missing name with a trailing separator are NotFound`() {
        if (hostFlavour == Flavour.Windows) return
        val missing = dir / "new"
        (dir / ".new.$A_WRITE_ID.tmp").writeRaw("half")

        assertEquals(Err(FileError.NotFound(slashed(missing))), slashed(missing).leftovers())
    }

    @Test
    fun `the leftovers of a folder named with a trailing separator are none`() {
        if (hostFlavour == Flavour.Windows) return
        val folder = dir / "sub"
        folder.createDirectories().assertSuccess()
        (dir / ".sub.$A_WRITE_ID.tmp").writeRaw("half")

        assertEquals(Ok(emptyList()), slashed(folder).leftovers())
    }

    @Test
    fun `a trailing separator on a file through a folder link is NotFound`() {
        if (hostFlavour == Flavour.Windows) return
        (dir / "real").createDirectories().assertSuccess()
        (dir / "real" / "a.txt").writeRaw("text")
        val link = dir / "link"
        link.createSymlink(Path("real")).assertSuccess()
        val through = slashed(link / "a.txt")

        assertEquals(Err(FileError.NotFound(through)), through.readText())
        assertEquals(Err(FileError.NotFound(through)), through.info())
        assertEquals(Err(FileError.NotFound(through)), through.fileType())
    }

    @Test
    fun `a delete of a file with a trailing separator through a folder link is NotFound and leaves the file`() {
        if (hostFlavour == Flavour.Windows) return
        (dir / "real").createDirectories().assertSuccess()
        val file = (dir / "real" / "a.txt").writeRaw("text")
        val link = dir / "link"
        link.createSymlink(Path("real")).assertSuccess()
        val through = slashed(link / "a.txt")

        if (deletesFileNamedAsFolder) {
            assertEquals(Ok(Unit), through.delete())
            return
        }
        assertEquals(Err(FileError.NotFound(through)), through.delete())
        assertEquals("text", file.readRaw())
    }

    /** [path] written with a trailing separator. */
    private fun slashed(path: Path): Path = Path("$path/")

    // As rename(2) answers ENOTDIR: a trailing separator names a folder, so no file or link lands there.
    @Test
    fun `a file moved to a missing name with a trailing separator is refused and stays`() {
        if (hostFlavour == Flavour.Windows) return
        val file = (dir / "a.txt").writeRaw("text")
        val target = slashed(dir / "x")

        assertEquals(Err(FileError.WriteFailed(target, SystemCause.NotFound, null)), file.moveTo(target))
        assertEquals(listOf(file), fileCalls.list(dir))
    }

    @Test
    fun `a file moved onto a file with a trailing separator is refused and leaves both`() {
        if (hostFlavour == Flavour.Windows) return
        val file = (dir / "a.txt").writeRaw("text")
        val other = (dir / "x").writeRaw("other")

        val refused = Err(FileError.WriteFailed(slashed(other), SystemCause.NotFound, null))
        assertEquals(refused, file.moveTo(slashed(other)))
        assertEquals(listOf("text", "other"), listOf(file.readRaw(), other.readRaw()))
    }

    @Test
    fun `a file moved to a missing name with a trailing separator through a folder link is refused and stays`() {
        if (hostFlavour == Flavour.Windows) return
        (dir / "real").createDirectories().assertSuccess()
        val file = (dir / "real" / "b.txt").writeRaw("text")
        val link = dir / "link"
        link.createSymlink(Path("real")).assertSuccess()
        val target = slashed(link / "c.txt")

        assertEquals(Err(FileError.WriteFailed(target, SystemCause.NotFound, null)), (link / "b.txt").moveTo(target))
        assertEquals(listOf(file), fileCalls.list(dir / "real"))
    }

    @Test
    fun `a file moved onto a file with a trailing separator through a folder link is refused and leaves both`() {
        if (hostFlavour == Flavour.Windows) return
        (dir / "real").createDirectories().assertSuccess()
        val file = (dir / "real" / "b.txt").writeRaw("text")
        val other = (dir / "real" / "c.txt").writeRaw("other")
        val link = dir / "link"
        link.createSymlink(Path("real")).assertSuccess()
        val target = slashed(link / "c.txt")

        assertEquals(Err(FileError.WriteFailed(target, SystemCause.NotFound, null)), (link / "b.txt").moveTo(target))
        assertEquals(listOf("text", "other"), listOf(file.readRaw(), other.readRaw()))
    }

    @Test
    fun `a link moved to a missing name with a trailing separator is refused and stays`() {
        if (hostFlavour == Flavour.Windows) return
        val link = dir / "link"
        link.createSymlink(Path("nowhere")).assertSuccess()
        val target = slashed(dir / "x")

        assertEquals(Err(FileError.WriteFailed(target, SystemCause.NotFound, null)), link.moveTo(target))
        assertEquals(listOf(link), fileCalls.list(dir))
    }

    @Test
    fun `a file moved onto a folder with a trailing separator is NotRegularFile`() {
        if (hostFlavour == Flavour.Windows) return
        val file = (dir / "a.txt").writeRaw("text")
        val folder = dir / "x"
        folder.createDirectories().assertSuccess()

        val refused = Err(FileError.NotRegularFile(slashed(folder), FileType.Directory))
        assertEquals(refused, file.moveTo(slashed(folder)))
    }

    @Test
    fun `a folder moved to a missing name with a trailing separator is moved there`() {
        if (hostFlavour == Flavour.Windows) return
        val folder = dir / "d"
        folder.createDirectories().assertSuccess()

        assertEquals(Ok(Unit), folder.moveTo(slashed(dir / "x")))
        assertEquals(listOf(dir / "x"), fileCalls.list(dir))
    }

    @Test
    fun `a folder moved onto a file with a trailing separator is refused and leaves both`() {
        if (hostFlavour == Flavour.Windows) return
        val folder = dir / "d"
        folder.createDirectories().assertSuccess()
        val file = (dir / "x").writeRaw("text")

        val refused = Err(FileError.WriteFailed(slashed(file), SystemCause.NotFound, null))
        assertEquals(refused, folder.moveTo(slashed(file)))
        assertEquals(setOf(folder, file), fileCalls.list(dir).toSet())
    }

    // As symlink(2) answers ENOENT for a missing name and EEXIST for a folder.
    @Test
    fun `a link made at a missing name with a trailing separator is refused and makes nothing`() {
        if (hostFlavour == Flavour.Windows) return
        val link = slashed(dir / "x")

        assertEquals(Err(FileError.WriteFailed(link, SystemCause.NotFound, null)), link.createSymlink(Path("t")))
        assertEquals(emptyList(), fileCalls.list(dir))
    }

    @Test
    fun `a link made at a folder with a trailing separator is AlreadyExists`() {
        if (hostFlavour == Flavour.Windows) return
        val folder = dir / "x"
        folder.createDirectories().assertSuccess()

        val refused = Err(FileError.AlreadyExists(slashed(folder), FileType.Directory))
        assertEquals(refused, slashed(folder).createSymlink(Path("t")))
    }
}
