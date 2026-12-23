package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Flavour
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What kern makes of a name ending in a separator where the system would not refuse it, or refuses it its own way,
 * checked on every host with calls that answer as those systems do.
 */
class TrailingSeparatorRulesTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    /** As Node on Windows, whose `ToNamespacedPath` drops the separator before every call. */
    private object SeparatorDropped : RemovalCalls {
        override fun probe(path: Path): PathProbe = SystemRemovals.probe(path.withoutTrailingSeparator())

        override fun isLink(path: Path): Boolean = SystemRemovals.isLink(path.withoutTrailingSeparator())

        override fun deleteLink(path: Path): Exception? = SystemRemovals.deleteLink(path.withoutTrailingSeparator())

        override fun delete(path: Path) = SystemRemovals.delete(path.withoutTrailingSeparator())
    }

    /**
     * As Win32, which refuses a name ending in a separator as invalid, unless a folder is there, and says NotFound for
     * a removal and for a lookup of the entry itself below links that go round.
     */
    private object LoopNotFound : RemovalCalls by SystemRemovals {
        override fun probe(path: Path): PathProbe = when {
            !path.hasTrailingSeparator || isFolderAt(path) -> SystemRemovals.probe(path)
            else -> PathProbe.Absent
        }

        override fun isLink(path: Path): Boolean = !path.hasTrailingSeparator && SystemRemovals.isLink(path)

        override fun delete(path: Path): Unit = throw OsCallFailure(SystemCause.NotFound, path, "windows error 3")
    }

    private fun slashed(path: Path): Path = Path("$path/")

    private fun linkTo(target: String): Path =
        (dir / "link").also { it.createSymlink(Path(target)).assertSuccess() }

    @Test
    fun `a system that drops the separator removes no file named with one`() {
        val file = (dir / "a.txt").writeRaw("text")

        assertEquals(Err(FileError.NotFound(slashed(file))), slashed(file).deleteWith(SeparatorDropped))
        assertEquals(Ok(Unit), slashed(file).deleteRecursivelyWith(SeparatorDropped))
        assertEquals("text", file.readRaw())
    }

    @Test
    fun `a system that drops the separator removes no link to a file named with one`() {
        val file = (dir / "a.txt").writeRaw("text")
        val link = linkTo("a.txt")

        assertEquals(Err(FileError.NotFound(slashed(link))), slashed(link).deleteWith(SeparatorDropped))
        assertEquals(Ok(Unit), slashed(link).deleteRecursivelyWith(SeparatorDropped))
        assertEquals(Ok(true), link.isSymlink())
        assertEquals("text", file.readRaw())
    }

    @Test
    fun `a system that drops the separator removes no link to a folder named with one`() {
        createDirectoriesRaw(dir / "real" / "sub")
        val link = linkTo("real")

        val refused = Err(FileError.WriteFailed(slashed(link), SystemCause.NotFound, null))
        assertEquals(refused, slashed(link).deleteWith(SeparatorDropped))
        assertEquals(refused, slashed(link).deleteRecursivelyWith(SeparatorDropped))
        assertEquals(Ok(true), link.isSymlink())
        assertEquals(listOf(dir / "real" / "sub"), fileCalls.list(dir / "real"))
    }

    @Test
    fun `a system that drops the separator removes no dangling link named with one`() {
        val link = linkTo("missing")

        assertEquals(Err(FileError.NotFound(slashed(link))), slashed(link).deleteWith(SeparatorDropped))
        assertEquals(Ok(true), link.isSymlink())
    }

    @Test
    fun `a system that drops the separator removes no link to itself named with one`() {
        val loop = linkTo("link")

        val refused = Err(FileError.Inaccessible(slashed(loop), SystemCause.Loop, null))
        assertEquals(refused, slashed(loop).deleteRecursivelyWith(SeparatorDropped))
        assertEquals(refused, slashed(loop).deleteWith(SeparatorDropped))
        assertEquals(Ok(true), loop.isSymlink())
    }

    @Test
    fun `a system that drops the separator removes a folder named with one`() {
        val folder = dir / "x"
        createDirectoriesRaw(folder / "sub")

        assertEquals(Ok(Unit), slashed(folder).deleteRecursivelyWith(SeparatorDropped))
        assertEquals(emptyList(), fileCalls.list(dir))
    }

    @Test
    fun `a removal that says NotFound at or below a link to itself is refused for the loop`() {
        val loop = linkTo("link")

        for (path in listOf(slashed(loop), loop / "x", slashed(loop / "x"))) {
            val refused = Err(FileError.Inaccessible(path, SystemCause.Loop, null))
            assertEquals(refused, path.deleteRecursivelyWith(LoopNotFound), "$path")
            assertEquals(refused, path.deleteWith(LoopNotFound), "$path")
        }
        assertEquals(Ok(true), loop.isSymlink())
    }

    @Test
    fun `a lookup by a system that drops the separator finds only a folder at a name ending in one`() {
        val file = (dir / "a.txt").writeRaw("text")
        val folder = dir / "x"
        createDirectoriesRaw(folder)

        assertEquals(Err(FileError.NotFound(slashed(file))), slashed(file).metadata(SeparatorDropped::probe))
        assertEquals(Ok(Found(FileType.Directory, -1L)), slashed(folder).metadata(SeparatorDropped::probe))
    }

    @Test
    fun `a root that is no folder is what the lookup finds there`() {
        val pipes = Path("\\\\.\\pipe\\", Flavour.Windows)

        val found = PathProbe.Present(Found(FileType.Other, -1L))
        assertEquals(found, pipes.probeAsNamed { found })
        val info = FileInfo(FileType.Other, 0L, WINDOWS_NO_TIME, null, null, null, null)
        assertEquals(Ok(info), pipes.infoWith { info })
        val named = Path("\\\\.\\pipe\\name\\", Flavour.Windows)
        assertEquals(PathProbe.Absent, named.probeAsNamed { found })
        assertEquals(Err(FileError.NotFound(named)), named.infoWith { info })
    }

    @Test
    fun `a delete of a folder named with a separator looks for a link once`() {
        val folder = dir / "x"
        createDirectoriesRaw(folder)
        val asked = mutableListOf<Path>()
        val recording = object : RemovalCalls by SystemRemovals {
            override fun isLink(path: Path): Boolean {
                asked += path
                return SystemRemovals.isLink(path)
            }
        }

        assertEquals(Ok(Unit), slashed(folder).deleteWith(recording))
        assertEquals(listOf(folder), asked)
    }

    @Test
    fun `a lookup by a system that finds nothing at a link to itself named with a separator is Inaccessible`() {
        val loop = slashed(linkTo("link"))

        assertEquals(Err(FileError.Inaccessible(loop, SystemCause.Loop, null)), loop.metadata(LoopNotFound::probe))
    }
}
