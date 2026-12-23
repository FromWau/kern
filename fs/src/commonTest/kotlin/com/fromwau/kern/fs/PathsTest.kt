package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.getOrNull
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
        val file = (dir / "a.txt").writeRaw("text")

        assertEquals(Err(FileError.NotFound(Path("$file/"))), Path("$file/").readText())
    }

    @Test
    fun `a read of a folder with a trailing separator is NotRegularFile`() {
        val folder = slashed(dir / "x").also { createDirectoriesRaw(it) }

        assertEquals(Err(FileError.NotRegularFile(folder, FileType.Directory)), folder.readText())
    }

    @Test
    fun `a write to a file with a trailing separator is NotFound and leaves the file`() {
        val file = (dir / "a.txt").writeRaw("text")

        assertEquals(Err(FileError.NotFound(Path("$file/"))), Path("$file/").writeText("new"))
        assertEquals("text", file.readRaw())
    }

    @Test
    fun `a write to a missing name with a trailing separator is NotFound and makes nothing`() {
        val missing = Path("${dir / "new"}/")

        assertEquals(Err(FileError.NotFound(missing)), missing.writeText("new"))
        assertEquals(emptyList(), fileCalls.list(dir))
    }

    @Test
    fun `the leftovers of a file named with a trailing separator are NotFound`() {
        val file = (dir / "a.txt").writeRaw("text")
        (dir / ".a.txt.$A_WRITE_ID.tmp").writeRaw("half")

        assertEquals(Err(FileError.NotFound(slashed(file))), slashed(file).leftovers())
    }

    @Test
    fun `the leftovers of a missing name with a trailing separator are NotFound`() {
        val missing = dir / "new"
        (dir / ".new.$A_WRITE_ID.tmp").writeRaw("half")

        assertEquals(Err(FileError.NotFound(slashed(missing))), slashed(missing).leftovers())
    }

    @Test
    fun `the leftovers of a folder named with a trailing separator are none`() {
        val folder = dir / "sub"
        folder.createDirectories().assertSuccess()
        (dir / ".sub.$A_WRITE_ID.tmp").writeRaw("half")

        assertEquals(Ok(emptyList()), slashed(folder).leftovers())
    }

    @Test
    fun `a trailing separator on a file through a folder link is NotFound`() {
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
        (dir / "real").createDirectories().assertSuccess()
        val file = (dir / "real" / "a.txt").writeRaw("text")
        val link = dir / "link"
        link.createSymlink(Path("real")).assertSuccess()
        val through = slashed(link / "a.txt")

        assertEquals(Err(FileError.NotFound(through)), through.delete())
        assertEquals("text", file.readRaw())
    }

    @Test
    fun `a delete of a file with a trailing separator is NotFound and leaves the file`() {
        val file = (dir / "a.txt").writeRaw("text")

        assertEquals(Err(FileError.NotFound(slashed(file))), slashed(file).delete())
        assertEquals("text", file.readRaw())
    }

    // As unlink(2) follows a link named with a trailing separator, to a file that is no folder (ENOTDIR).
    @Test
    fun `a delete of a link to a file with a trailing separator is NotFound and leaves the link`() {
        (dir / "a.txt").writeRaw("text")
        val link = dir / "link"
        link.createSymlink(Path("a.txt")).assertSuccess()

        assertEquals(Err(FileError.NotFound(slashed(link))), slashed(link).delete())
        assertEquals(Ok(true), link.isSymlink())
    }

    // As rmdir(2) refuses a link to a folder named with a trailing separator (ENOTDIR): the link is no folder itself.
    @Test
    fun `a delete of a link to a folder with a trailing separator is refused and leaves the link`() {
        (dir / "real").createDirectories().assertSuccess()
        val link = dir / "link"
        link.createSymlink(Path("real")).assertSuccess()

        assertEquals(Err(FileError.WriteFailed(slashed(link), SystemCause.NotFound, null)), slashed(link).delete())
        assertEquals(Ok(true), link.isSymlink())
    }

    @Test
    fun `a recursive delete of a link to a folder with a trailing separator is refused and removes nothing`() {
        val real = dir / "real"
        (real / "sub").createDirectories().assertSuccess()
        val file = (real / "a.txt").writeRaw("text")
        val nested = (real / "sub" / "b.txt").writeRaw("nested")
        val link = dir / "link"
        link.createSymlink(Path("real")).assertSuccess()

        val refused = Err(FileError.WriteFailed(slashed(link), SystemCause.NotFound, null))
        assertEquals(refused, slashed(link).deleteRecursively())
        assertEquals(Ok(true), link.isSymlink())
        assertEquals(setOf(file, real / "sub"), fileCalls.list(real).toSet())
        assertEquals(listOf("text", "nested"), listOf(file.readRaw(), nested.readRaw()))
    }

    @Test
    fun `a recursive delete of a link to itself with a trailing separator is refused as a delete refuses it`() {
        val loop = dir / "loop"
        loop.createSymlink(Path("loop")).assertSuccess()

        val refused = Err(FileError.Inaccessible(slashed(loop), SystemCause.Loop, null))
        assertEquals(refused, slashed(loop).deleteRecursively())
        assertEquals(refused, slashed(loop).delete())
        assertEquals(Ok(true), loop.isSymlink())
        loop.delete().assertSuccess()
    }

    @Test
    fun `a recursive delete below a link to itself is refused as a delete refuses it`() {
        val below = dir / "loop" / "x"
        (dir / "loop").createSymlink(Path("loop")).assertSuccess()

        val refused = Err(FileError.Inaccessible(below, SystemCause.Loop, null))
        assertEquals(refused, below.deleteRecursively())
        assertEquals(refused, below.delete())
        (dir / "loop").delete().assertSuccess()
    }

    @Test
    fun `a recursive delete of a link to a file with a trailing separator is done already and leaves both`() {
        val file = (dir / "a.txt").writeRaw("text")
        val link = dir / "link"
        link.createSymlink(Path("a.txt")).assertSuccess()

        assertEquals(Ok(Unit), slashed(link).deleteRecursively())
        assertEquals(Ok(true), link.isSymlink())
        assertEquals("text", file.readRaw())
    }

    @Test
    fun `a recursive delete of a folder with a trailing separator removes the tree`() {
        val folder = dir / "x"
        (folder / "sub").createDirectories().assertSuccess()
        (folder / "sub" / "a.txt").writeRaw("text")

        assertEquals(Ok(Unit), slashed(folder).deleteRecursively())
        assertEquals(emptyList(), fileCalls.list(dir))
    }

    @Test
    fun `a recursive delete of a missing name with a trailing separator is done already`() {
        assertEquals(Ok(Unit), slashed(dir / "missing").deleteRecursively())
    }

    @Test
    fun `a link named with a trailing separator is looked through and is no link`() {
        (dir / "real").createDirectories().assertSuccess()
        (dir / "a.txt").writeRaw("text")
        val toFolder = dir / "folder-link"
        toFolder.createSymlink(Path("real")).assertSuccess()
        val toFile = dir / "file-link"
        toFile.createSymlink(Path("a.txt")).assertSuccess()

        assertEquals(Ok(false), slashed(toFolder).isSymlink())
        assertEquals(Err(FileError.NotFound(slashed(toFile))), slashed(toFile).isSymlink())
    }

    // As open(2) answers EISDIR for O_CREAT on a name with a trailing separator, whatever is there.
    @Test
    fun `an append to a file with a trailing separator is refused as a folder and leaves the file`() {
        val file = (dir / "a.txt").writeRaw("text")

        val refused = Err(FileError.WriteFailed(slashed(file), SystemCause.IsADirectory, null))
        assertEquals(refused, slashed(file).openAppend().also { opened -> opened.getOrNull()?.close() })
        assertEquals("text", file.readRaw())
    }

    @Test
    fun `an append to a name with a trailing separator below a missing folder makes no folder`() {
        val missing = slashed(dir / "sub" / "new")

        val refused = missing.openAppend().assertError<FileError.WriteFailed>()
        assertEquals(SystemCause.IsADirectory, refused.cause)
        // Refused by kern before the system is asked, whose answer differs.
        assertNull(refused.exception)
        assertEquals(emptyList(), fileCalls.list(dir))
    }

    @Test
    fun `an append to a folder with a trailing separator is NotRegularFile`() {
        val folder = slashed(dir / "x").also { createDirectoriesRaw(it) }

        assertEquals(Err(FileError.NotRegularFile(folder, FileType.Directory)), folder.openAppend())
    }

    @Test
    fun `an append to a missing name with a trailing separator is refused as a folder and makes nothing`() {
        val missing = slashed(dir / "new")

        val refused = Err(FileError.WriteFailed(missing, SystemCause.IsADirectory, null))
        assertEquals(refused, missing.openAppend().also { opened -> opened.getOrNull()?.close() })
        assertEquals(emptyList(), fileCalls.list(dir))
    }

    @Test
    fun `a lock on a file with a trailing separator is refused as a folder`() {
        if (!locksHere) return println(NO_LOCKS)
        val file = (dir / "a.txt").writeRaw("text")

        val refused = Err(FileError.LockFailed(slashed(file), SystemCause.IsADirectory, null))
        assertEquals(refused, slashed(file).tryLock().also { held -> held.getOrNull()?.close() })
    }

    @Test
    fun `a lock on a missing name with a trailing separator is refused as a folder and makes nothing`() {
        if (!locksHere) return println(NO_LOCKS)
        val missing = slashed(dir / "new")

        val refused = Err(FileError.LockFailed(missing, SystemCause.IsADirectory, null))
        assertEquals(refused, missing.tryLock().also { held -> held.getOrNull()?.close() })
        assertEquals(emptyList(), fileCalls.list(dir))
    }

    @Test
    fun `a lock on a name with a trailing separator below a missing folder makes no folder`() {
        if (!locksHere) return println(NO_LOCKS)
        val refused = slashed(dir / "sub" / "new").tryLock().assertError<FileError.LockFailed>()

        assertEquals(SystemCause.IsADirectory, refused.cause)
        assertNull(refused.exception)
        assertEquals(emptyList(), fileCalls.list(dir))
    }

    @Test
    fun `a lock on a folder with a trailing separator is NotRegularFile`() {
        if (!locksHere) return println(NO_LOCKS)
        val folder = slashed(dir / "x").also { createDirectoriesRaw(it) }

        assertEquals(Err(FileError.NotRegularFile(folder, FileType.Directory)), folder.tryLock())
    }

    @Test
    fun `a delete of a folder that holds entries fails with a trailing separator as without`() {
        val folder = dir / "x"
        createDirectoriesRaw(folder / "sub")

        val plain = folder.delete().assertError<FileError.WriteFailed>()
        val named = slashed(folder).delete().assertError<FileError.WriteFailed>()
        assertEquals(plain.cause, named.cause)
        assertEquals(listOf(folder / "sub"), fileCalls.list(folder))
    }

    @Test
    fun `a folder with a trailing separator lists its entries`() {
        val folder = dir / "x"
        createDirectoriesRaw(folder / "sub")

        assertEquals(Ok(listOf(folder / "sub")), slashed(folder).list())
    }

    @Test
    fun `a trailing separator on a link is no link to read`() {
        createDirectoriesRaw(dir / "real")
        val link = dir / "link"
        link.createSymlink(Path("real")).assertSuccess()

        val refused = Err(FileError.NotASymlink(slashed(link), FileType.Directory))
        assertEquals(refused, slashed(link).readSymlink())
    }

    @Test
    fun `a link switched at a missing name with a trailing separator is refused and makes nothing`() {
        val missing = slashed(dir / "sub" / "x")

        val refused = missing.switchSymlinkTo(Path("t")).assertError<FileError.WriteFailed>()
        assertEquals(SystemCause.NotFound, refused.cause)
        assertEquals(emptyList(), fileCalls.list(dir))
    }

    @Test
    fun `a link made at a file with a trailing separator is refused and leaves the file`() {
        val file = (dir / "a.txt").writeRaw("text")

        val refused = Err(FileError.WriteFailed(slashed(file), SystemCause.NotFound, null))
        assertEquals(refused, slashed(file).createSymlink(Path("t")))
        assertEquals("text", file.readRaw())
    }

    /** [path] written with a trailing separator. */
    private fun slashed(path: Path): Path = Path("$path/")

    // As rename(2) answers ENOTDIR: a trailing separator names a folder, so no file or link lands there.
    @Test
    fun `a file moved to a missing name with a trailing separator is refused and stays`() {
        val file = (dir / "a.txt").writeRaw("text")
        val target = slashed(dir / "x")

        assertEquals(Err(FileError.WriteFailed(target, SystemCause.NotFound, null)), file.moveTo(target))
        assertEquals(listOf(file), fileCalls.list(dir))
    }

    @Test
    fun `a file moved onto a file with a trailing separator is refused and leaves both`() {
        val file = (dir / "a.txt").writeRaw("text")
        val other = (dir / "x").writeRaw("other")

        val refused = Err(FileError.WriteFailed(slashed(other), SystemCause.NotFound, null))
        assertEquals(refused, file.moveTo(slashed(other)))
        assertEquals(listOf("text", "other"), listOf(file.readRaw(), other.readRaw()))
    }

    @Test
    fun `a file moved to a missing name with a trailing separator through a folder link is refused and stays`() {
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
        val link = dir / "link"
        link.createSymlink(Path("nowhere")).assertSuccess()
        val target = slashed(dir / "x")

        assertEquals(Err(FileError.WriteFailed(target, SystemCause.NotFound, null)), link.moveTo(target))
        assertEquals(listOf(link), fileCalls.list(dir))
    }

    @Test
    fun `a folder moved onto a link to a folder with a trailing separator is refused and both stay`() {
        val folder = dir / "folder"
        folder.createDirectories().assertSuccess()
        (dir / "real").createDirectories().assertSuccess()
        val link = dir / "link"
        link.createSymlink(Path("real")).assertSuccess()

        assertEquals(
            Err(FileError.WriteFailed(slashed(link), SystemCause.NotFound, null)),
            folder.moveTo(slashed(link)),
        )
        assertEquals(setOf(folder, dir / "real", link), fileCalls.list(dir).toSet())
        assertEquals(Ok(true), link.isSymlink())
    }

    @Test
    fun `a link to a folder moved with a trailing separator is refused and stays`() {
        (dir / "real").createDirectories().assertSuccess()
        val link = dir / "link"
        link.createSymlink(Path("real")).assertSuccess()
        val target = dir / "x"

        assertEquals(Err(FileError.WriteFailed(target, SystemCause.NotFound, null)), slashed(link).moveTo(target))
        assertEquals(setOf(dir / "real", link), fileCalls.list(dir).toSet())
        assertEquals(Ok(true), link.isSymlink())
    }

    @Test
    fun `a link to a folder moved with a trailing separator below a missing folder makes no folder`() {
        (dir / "real").createDirectories().assertSuccess()
        val link = dir / "link"
        link.createSymlink(Path("real")).assertSuccess()
        val target = dir / "missing" / "x"

        assertEquals(Err(FileError.WriteFailed(target, SystemCause.NotFound, null)), slashed(link).moveTo(target))
        assertEquals(setOf(dir / "real", link), fileCalls.list(dir).toSet())
    }

    @Test
    fun `a file moved onto a link to a folder with a trailing separator is NotRegularFile and both stay`() {
        val file = (dir / "a.txt").writeRaw("text")
        (dir / "real").createDirectories().assertSuccess()
        val link = dir / "link"
        link.createSymlink(Path("real")).assertSuccess()

        val refused = Err(FileError.NotRegularFile(slashed(link), FileType.Directory))
        assertEquals(refused, file.moveTo(slashed(link)))
        assertEquals("text", file.readRaw())
        assertEquals(Ok(true), link.isSymlink())
    }

    @Test
    fun `a file moved onto a folder with a trailing separator is NotRegularFile`() {
        val file = (dir / "a.txt").writeRaw("text")
        val folder = dir / "x"
        folder.createDirectories().assertSuccess()

        val refused = Err(FileError.NotRegularFile(slashed(folder), FileType.Directory))
        assertEquals(refused, file.moveTo(slashed(folder)))
    }

    @Test
    fun `a folder moved to a missing name with a trailing separator is moved there`() {
        val folder = dir / "d"
        folder.createDirectories().assertSuccess()

        assertEquals(Ok(Unit), slashed(folder).moveTo(slashed(dir / "x")))
        assertEquals(listOf(dir / "x"), fileCalls.list(dir))
    }

    @Test
    fun `a folder moved onto a file with a trailing separator is refused and leaves both`() {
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
        val link = slashed(dir / "x")

        assertEquals(Err(FileError.WriteFailed(link, SystemCause.NotFound, null)), link.createSymlink(Path("t")))
        assertEquals(emptyList(), fileCalls.list(dir))
    }

    @Test
    fun `a link made at a folder with a trailing separator is AlreadyExists`() {
        val folder = dir / "x"
        folder.createDirectories().assertSuccess()

        val refused = Err(FileError.AlreadyExists(slashed(folder), FileType.Directory))
        assertEquals(refused, slashed(folder).createSymlink(Path("t")))
    }

    @Test
    fun `a link or a file put at a link to itself named with a trailing separator is refused for the loop`() {
        val loop = (dir / "loop").also { it.createSymlink(Path("loop")).assertSuccess() }
        val file = (dir / "a.txt").writeRaw("text")

        for (path in listOf(slashed(loop), slashed(loop / "x"))) {
            val refused = Err(FileError.Inaccessible(path, SystemCause.Loop, null))
            assertEquals(refused, path.createSymlink(Path("t")), "createSymlink $path")
            assertEquals(refused, path.switchSymlinkTo(Path("t")), "switchSymlinkTo $path")
            assertEquals(refused, file.moveTo(path), "moveTo $path")
            assertEquals(refused, path.openAppend(), "openAppend $path")
            if (locksHere) assertEquals(refused, path.tryLock(), "tryLock $path")
        }
        assertEquals(setOf(loop, file), fileCalls.list(dir).toSet())
    }

    @Test
    fun `a link or a file put at a name with a trailing separator below a folder that may not be entered is Denied`() {
        if (!chmodHere) return println(NO_CHMOD)
        val closed = (dir / "n").also { createDirectoriesRaw(it) }
        val _ = (closed / "f").writeRaw("text")
        val file = (dir / "a.txt").writeRaw("text")

        closed.whileUnlistable {
            for (path in listOf(slashed(closed / "zz"), slashed(closed / "f"))) {
                val refused = Err(FileError.Inaccessible(path, SystemCause.Denied, null))
                assertEquals(refused, path.createSymlink(Path("t")), "createSymlink $path")
                assertEquals(refused, path.switchSymlinkTo(Path("t")), "switchSymlinkTo $path")
                assertEquals(refused, file.moveTo(path), "moveTo $path")
                assertEquals(refused, path.openAppend(), "openAppend $path")
                if (locksHere) assertEquals(refused, path.tryLock(), "tryLock $path")
            }
        }
    }

    @Test
    fun `a move or a link switch to a name with a trailing separator names the level above that is no folder`() {
        val file = (dir / "a.txt").writeRaw("text")
        val dangling = (dir / "dang").also { it.createSymlink(Path("missing")).assertSuccess() }

        val belowFile = Err(FileError.NotADirectory(file, FileType.Regular))
        assertEquals(belowFile, dangling.moveTo(slashed(file / "x")))
        assertEquals(belowFile, slashed(file / "x").switchSymlinkTo(Path("t")))
        val belowDangling = Err(FileError.WriteFailed(dangling, SystemCause.AlreadyExists, null))
        assertEquals(belowDangling, file.moveTo(slashed(dangling / "x")))
        assertEquals(belowDangling, slashed(dangling / "x").switchSymlinkTo(Path("t")))
        assertEquals(setOf(file, dangling), fileCalls.list(dir).toSet())
    }
}
