package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class DotNamesTest {
    private val dir = newTempDir()
    private val dst = (dir / "dst").also { createDirectoriesRaw(it) }

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `a write of a path ending in dot dot below a folder is NotRegularFile and creates nothing`() {
        createDirectoriesRaw(dst / "a")
        val source = (dir / "source.toml").writeRaw("x")
        val target = dst / "a" / "ok" / ".."
        val refused = Err(FileError.NotRegularFile(target, FileType.Directory))

        assertEquals(refused, target.writeText("x"))
        assertEquals(refused, target.writeBytes(byteArrayOf(1), mode = WriteMode.InPlace))
        assertEquals(refused, source.copyTo(target))
        assertEquals(emptyList(), fileCalls.list(dst / "a"))
    }

    @Test
    fun `a write of a path ending in a dot name where nothing is there is NotFound and creates nothing`() {
        val missing = dst / "new" / "x" / ".."
        val gone = dst / "gone" / "."
        val source = (dir / "source.toml").writeRaw("x")

        assertEquals(Err(FileError.NotFound(missing)), missing.writeText("x"))
        assertEquals(Err(FileError.NotFound(gone)), gone.writeText("x"))
        assertEquals(Err(FileError.NotFound(gone)), source.copyTo(gone))
        assertEquals(emptyList(), fileCalls.list(dst))
    }

    @Test
    fun `a write of a path ending in a dot name that names a file is NotADirectory naming that file`() {
        val file = (dst / "notes.txt").writeRaw("kept")
        val throughFile = dst / "notes.txt" / "."
        val source = (dir / "source.toml").writeRaw("x")
        val refused = Err(FileError.NotADirectory(file, FileType.Regular))

        assertEquals(refused, throughFile.writeText("x"))
        assertEquals(refused, throughFile.writeBytes(byteArrayOf(1), mode = WriteMode.InPlace))
        assertEquals(refused, source.copyTo(throughFile))
        assertEquals("kept", file.readRaw())
        assertEquals(listOf(file), fileCalls.list(dst))
    }

    @Test
    fun `a delete of a path ending in a dot name is InvalidName DotName and removes nothing`() {
        createDirectoriesRaw(dst / "tree" / "inner")
        val up = dst / "tree" / "inner" / ".."
        val here = dst / "tree" / "inner" / "."

        assertEquals(Err(FileError.InvalidName(up, NameProblem.DotName)), up.delete())
        assertEquals(Err(FileError.InvalidName(here, NameProblem.DotName)), here.delete())
        assertEquals(Err(FileError.InvalidName(Path("."), NameProblem.DotName)), Path(".").delete())
        assertEquals(listOf(dst / "tree" / "inner"), fileCalls.list(dst / "tree"))
    }

    @Test
    fun `a recursive delete of a path ending in a dot name is InvalidName DotName and removes nothing`() {
        createDirectoriesRaw(dst / "tree" / "inner")
        (dst / "tree" / "inner" / "a.txt").writeRaw("a")
        val up = dst / "tree" / "inner" / "gone" / ".." / ".."
        val here = dst / "tree" / "."

        assertEquals(Err(FileError.InvalidName(up, NameProblem.DotName)), up.deleteRecursively())
        assertEquals(Err(FileError.InvalidName(here, NameProblem.DotName)), here.deleteRecursively())
        assertEquals("a", (dst / "tree" / "inner" / "a.txt").readRaw())
    }

    @Test
    fun `a move from or to a path ending in a dot name is InvalidName DotName and moves nothing`() {
        createDirectoriesRaw(dst / "tree" / "inner")
        val source = (dir / "source.toml").writeRaw("x")
        val up = dst / "tree" / "inner" / ".."
        val here = dst / "tree" / "."

        assertEquals(Err(FileError.InvalidName(up, NameProblem.DotName)), up.moveTo(dir / "moved"))
        assertEquals(Err(FileError.InvalidName(here, NameProblem.DotName)), source.moveTo(here))
        assertEquals(Err(FileError.InvalidName(up, NameProblem.DotName)), source.moveTo(up))
        assertEquals("x", source.readRaw())
        assertEquals(listOf(dst / "tree" / "inner"), fileCalls.list(dst / "tree"))
    }

    @Test
    fun `createDirectories of a path ending in a dot makes the folder it names`() {
        assertEquals(Ok(Unit), (dst / "new" / ".").createDirectories())
        assertEquals(FileType.Directory, followedFoundOrNull(dst / "new")?.type)
    }

    @Test
    fun `a writer on a path ending in a dot makes the folder it names`() {
        (dst / "made" / ".").writer().assertSuccess().close()
        assertEquals(FileType.Directory, followedFoundOrNull(dst / "made")?.type)
    }

    @Test
    fun `a dot name before the last name is read by name`() {
        createDirectoriesRaw(dst / "tree")
        (dst / "tree" / "a.txt").writeRaw("a")

        assertEquals(Ok(Unit), (dst / "tree" / "." / "a.txt").delete())
        assertEquals(emptyList(), fileCalls.list(dst / "tree"))
    }
}
