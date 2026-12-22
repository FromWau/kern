package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** deleteRecursively, mostly where it holds each folder open: Linux, iOS and the JVM. */
class DeleteHeldFoldersTest {
    private val dir = newTempDir()
    private val links = TestLinks()
    private val name = "d".repeat(200)
    private val upper = dir / "upper"
    private val lower = dir / "lower"
    private val levels = foldersUnderPathMax(upper, name)

    /** Where [lower] is moved to, below [upper]'s own folders, so its real path passes PATH_MAX. */
    private val lowerMoved = chain(upper) / "lower"

    private fun chain(from: Path): Path = (1..levels).fold(from) { path, _ -> path / name }

    @AfterTest
    fun cleanUp() {
        links.removeAll()
        if (followedExists(lowerMoved)) fileCalls.move(lowerMoved, lower)
        dir.deleteTree()
    }

    /** Whether this platform holds a folder open while removing its entries, rather than reaching it by its path. */
    private fun holdsFoldersOpen(): Boolean = holdFolder(dir).use { it !is PathLevel }

    @Test
    fun `a folder swapped for a link while its entries are removed leaves what the link leads to alone`() {
        if (!holdsFoldersOpen()) return println(NO_FOLDER_HELD)
        val victim = dir / "victim"
        val tree = dir / "tree"
        createDirectoriesRaw(victim)
        createDirectoriesRaw(tree / "sub")
        for (file in listOf("a.txt", "b.txt")) {
            (victim / file).writeRaw("kept")
            (tree / "sub" / file).writeRaw("x")
        }
        var swapped = false
        val swapSub = { listed: Path ->
            if (!swapped && listed == tree / "sub") {
                swapped = true
                fileCalls.move(tree / "sub", dir / "moved")
                links.make(tree / "sub", victim)
            }
        }

        val _ = tree.deleteRecursivelyWith { path -> SwappingFolder(holdFolder(path), path, swapSub) }

        assertTrue(swapped)
        assertEquals("kept", (victim / "a.txt").readRaw())
        assertEquals("kept", (victim / "b.txt").readRaw())
        assertEquals(emptyList(), fileCalls.list(dir / "moved"))
    }

    @Test
    fun `a folder named with a trailing separator and swapped for a link when opened leaves its target alone`() {
        val victim = dir / "victim"
        val tree = dir / "tree"
        createDirectoriesRaw(victim)
        createDirectoriesRaw(tree)
        (victim / "keep").writeRaw("kept")
        (tree / "a.txt").writeRaw("x")

        val removed = Path("$tree/").deleteRecursivelyWith { path ->
            fileCalls.move(tree, dir / "moved")
            links.make(tree, Path("victim"))
            holdFolder(path)
        }

        // As text, since paths that differ only in a trailing separator are equal.
        assertEquals("$tree/", removed.assertError<FileError.WriteFailed>().path.toString())
        assertEquals("kept", (victim / "keep").readRaw())
        assertEquals(Ok(true), tree.isSymlink())
    }

    @Test
    fun `a tree deeper than PATH_MAX is removed`() {
        if (!holdsFoldersOpen()) return println(NO_FOLDER_HELD)
        createDirectoriesRaw(chain(upper))
        val deepest = chain(lower)
        createDirectoriesRaw(deepest / "inner")
        (deepest / "f").writeRaw("f")
        (deepest / "inner" / "g").writeRaw("g")
        // Each path handed to the system stays short: the move names both ends by paths under PATH_MAX.
        fileCalls.move(lower, lowerMoved)
        assertTrue(chain(lowerMoved).toString().encodeToByteArray().size > hostPathMaxBytes)

        assertEquals(Ok(Unit), upper.deleteRecursively())
        assertFalse(followedExists(upper))
    }

    @Test
    fun `an empty folder that may not be listed goes with its tree`() {
        if (!hasPermissions()) return
        val tree = dir / "tree"
        val locked = tree / "locked"
        createDirectoriesRaw(locked)
        (tree / "f.txt").writeRaw("f")
        locked.chmod(0).assertSuccess()
        // Root lists it anyway, which leaves nothing to observe.
        if (locked.list() is Result.Success) return locked.chmod(0b111_000_000).assertSuccess()

        val removed = tree.deleteRecursively()

        if (followedExists(locked)) locked.chmod(0b111_000_000).assertSuccess()
        assertEquals(Ok(Unit), removed)
        assertFalse(followedExists(tree))
    }

    /** [inner], at [at], that calls [afterList] with each folder's path once it has listed it. */
    private class SwappingFolder(
        private val inner: HeldFolder,
        private val at: Path,
        private val afterList: (Path) -> Unit,
    ) : HeldFolder {
        override fun list(): List<OsString> = inner.list().also { afterList(at) }

        override fun child(name: OsString): HeldFolder = SwappingFolder(inner.child(name), at / name, afterList)

        override fun remove(
            name: OsString,
            folder: Boolean,
        ) = inner.remove(name, folder)

        override fun close() = inner.close()
    }
}
