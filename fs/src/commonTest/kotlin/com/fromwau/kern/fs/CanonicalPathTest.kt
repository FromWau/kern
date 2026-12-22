package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Flavour
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.hostFlavour
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class CanonicalPathTest {
    private val dir = newTempDir()
    private val real = dir.realPath().assertSuccess()
    private val links = TestLinks()

    @AfterTest
    fun cleanUp() {
        links.removeAll()
        dir.deleteTree()
    }

    @Test
    fun `an existing path is its real path`() {
        val file = (dir / "a.txt").writeRaw("a")

        assertEquals(file.realPath(), file.canonicalPath())
    }

    @Test
    fun `a missing leaf is appended to the real path of its folder`() {
        assertEquals(Ok(real / "missing.txt"), (dir / "missing.txt").canonicalPath())
    }

    @Test
    fun `a missing chain drops dot and applies dot dot by name`() {
        val path = Path(dir, "gone", ".", "deeper", "..", "kept", "a.txt")

        assertEquals(Ok(Path(real, "gone", "kept", "a.txt")), path.canonicalPath())
    }

    @Test
    fun `a relative path is resolved against the working directory`() {
        if (!workingDirectoryHere) return println(NO_WORKING_DIRECTORY)
        val name = "kern-missing-${dir.nameOrEmpty()}"

        assertEquals(Ok(Path(".").realPath().assertSuccess() / name), Path(name).canonicalPath())
    }

    @Test
    fun `a missing rest below a regular file is NotFound as a lookup of it is`() {
        val file = (dir / "a.txt").writeRaw("a")
        val below = file / "x"

        assertEquals(Err(FileError.NotFound(below)), below.canonicalPath())
        assertEquals(Err(FileError.NotFound(below)), below.fileType())
    }

    @Test
    fun `an empty path is NotFound`() {
        assertEquals(Err(FileError.NotFound(Path(""))), Path("").canonicalPath())
    }

    @Test
    fun `the answer for a missing folder is the one it gets once the folder exists`() {
        val path = dir / "later" / "a.txt"
        val before = path.canonicalPath()
        createDirectoriesRaw(dir / "later")

        assertEquals(before, path.canonicalPath())
    }

    @Test
    fun `a dangling link is followed to where its target will be`() {
        links.make(dir / "current", Path("release"))

        assertEquals(Ok(real / "release" / "a.txt"), (dir / "current" / "a.txt").canonicalPath())
        assertEquals(Ok(real / "release"), (dir / "current").canonicalPath())
    }

    @Test
    fun `the answer through a dangling link is the one it gets once the target exists`() {
        links.make(dir / "current", Path("release"))
        val path = dir / "current" / "cfg" / "app.toml"
        val before = path.canonicalPath()
        createDirectoriesRaw(dir / "release" / "cfg")

        assertEquals(Ok(real / "release" / "cfg" / "app.toml"), before)
        assertEquals(before, path.canonicalPath())
    }

    @Test
    fun `a file is read and written through a link made while its folder target was missing`() {
        links.make(dir / "current", Path("release"))
        createDirectoriesRaw(dir / "release" / "cfg")
        (dir / "release" / "cfg" / "app.toml").writeRaw("a = 1")
        val path = dir / "current" / "cfg" / "app.toml"

        assertEquals(Ok("a = 1"), path.readText())
        assertEquals(Ok(FileType.Regular), path.fileType())
        assertEquals(Ok(real / "release" / "cfg" / "app.toml"), path.realPath())
        path.writeText("a = 2").assertSuccess()
        assertEquals("a = 2", (dir / "release" / "cfg" / "app.toml").readRaw())
    }

    @Test
    fun `a dangling link to an absolute target is followed there`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        links.make(dir / "abs", real / "elsewhere" / "deep")

        assertEquals(Ok(real / "elsewhere" / "deep" / "x"), (dir / "abs" / "x").canonicalPath())
    }

    @Test
    fun `a dot dot after a dangling link is taken from its target`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        createDirectoriesRaw(dir / "sub")
        links.make(dir / "sub" / "dl", Path("../gone/inner"))

        assertEquals(Ok(real / "gone" / "x"), (dir / "sub" / "dl" / ".." / "x").canonicalPath())
    }

    @Test
    fun `a chain of dangling links is followed to its end`() {
        links.make(dir / "first", Path("second"))
        links.make(dir / "second", Path("third"))

        assertEquals(Ok(real / "third" / "a.txt"), (dir / "first" / "a.txt").canonicalPath())
    }

    /** Lookups as Win32 makes them, each `..` taken away by name with the name before it before anything is read. */
    private fun Path.canonicalPathAsWin32(): Result<Path, FileError.LookupError> =
        canonicalPath(dotDotByName = true) { it.byNames() }

    @Test
    fun `a dot dot after a dangling link is taken from its target where the system takes dot dot by name`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        createDirectoriesRaw(dir / "sub")
        links.make(dir / "sub" / "dl", Path("../gone/inner"))

        assertEquals(Ok(real / "gone" / "x"), (dir / "sub" / "dl" / ".." / "x").canonicalPathAsWin32())
    }

    @Test
    fun `a dot dot after a regular file is NotFound where the system takes dot dot by name as on Linux`() {
        val path = (dir / "a.txt").writeRaw("a") / ".." / "x"

        assertEquals(Err(FileError.NotFound(path)), path.canonicalPathAsWin32())
        if (hostFlavour != Flavour.Windows) assertEquals(Err(FileError.NotFound(path)), path.canonicalPath())
    }

    @Test
    fun `a dot dot after a link to a folder is taken from its target by realPath where the system takes it by name`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        createDirectoriesRaw(dir / "t" / "inner")
        (dir / "t" / "x").writeRaw("x")
        createDirectoriesRaw(dir / "sub")
        links.make(dir / "sub" / "dl", Path("../t/inner"))
        val path = dir / "sub" / "dl" / ".." / "x"

        assertEquals(Ok(real / "t" / "x"), path.realPath(dotDotByName = true) { it.byNames() })
        assertEquals(path.canonicalPathAsWin32(), path.realPath(dotDotByName = true) { it.byNames() })
        assertEquals(Ok(real / "t" / "x"), path.realPath())
    }

    @Test
    fun `a link after a dot dot is followed where the system takes dot dot by name`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        createDirectoriesRaw(dir / "a")
        createDirectoriesRaw(dir / "t")
        links.make(dir / "l", Path("t"))

        assertEquals(Ok(real / "t" / "x"), (dir / "a" / ".." / "l" / "x").canonicalPathAsWin32())
    }

    @Test
    fun `a dot dot path under a folder it may not search is Inaccessible by its own name when dot dot goes by name`() {
        if (!chmodHere) return println(NO_CHMOD)
        createDirectoriesRaw(dir / "a")
        val locked = dir / "locked"
        createDirectoriesRaw(locked / "inner")
        val path = dir / "a" / ".." / "locked" / "inner"

        locked.whileUnlistable {
            val byName = path.realPath(dotDotByName = true) { it.byNames() }
            val plain = path.realPath()
            // Inaccessible equals by path and cause, whatever exception it carries.
            assertEquals(Err(FileError.Inaccessible(path, SystemCause.Denied, exception = null)), byName)
            assertEquals(Err(FileError.Inaccessible(path, SystemCause.Denied, exception = null)), plain)
        }
    }
}
