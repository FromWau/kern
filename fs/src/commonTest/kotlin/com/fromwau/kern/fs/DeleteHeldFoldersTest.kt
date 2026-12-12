package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

/** deleteRecursively, mostly where it holds each folder open: Linux, iOS and the JVM. */
class DeleteHeldFoldersTest {
    private val dir = newTempDir()
    private val links = TestLinks()
    private val name = "d".repeat(200)
    private val upper = dir / "upper"
    private val lower = dir / "lower"

    /** Where [lower] is moved to, below [upper]'s own folders, so its real path passes PATH_MAX. */
    private val lowerMoved = chain(upper) / "lower"

    private fun chain(from: Path): Path = (1..LEVELS).fold(from) { path, _ -> path / name }

    @AfterTest
    fun cleanUp() {
        links.removeAll()
        if (SystemFileSystem.exists(lowerMoved)) SystemFileSystem.atomicMove(lowerMoved, lower)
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
                SystemFileSystem.atomicMove(tree / "sub", dir / "moved")
                links.make(tree / "sub", victim)
            }
        }

        val _ = tree.deleteRecursivelyWith { path -> SwappingFolder(holdFolder(path), path, swapSub) }

        assertTrue(swapped)
        assertEquals("kept", (victim / "a.txt").readRaw())
        assertEquals("kept", (victim / "b.txt").readRaw())
        assertEquals(emptyList(), SystemFileSystem.list(dir / "moved"))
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
        SystemFileSystem.atomicMove(lower, lowerMoved)
        assertTrue(chain(lowerMoved).toString().encodeToByteArray().size > PATH_MAX_BYTES)

        assertEquals(Ok(Unit), upper.deleteRecursively())
        assertFalse(SystemFileSystem.exists(upper))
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

        if (SystemFileSystem.exists(locked)) locked.chmod(0b111_000_000).assertSuccess()
        assertEquals(Ok(Unit), removed)
        assertFalse(SystemFileSystem.exists(tree))
    }

    /** [inner], at [at], that calls [afterList] with each folder's path once it has listed it. */
    private class SwappingFolder(
        private val inner: HeldFolder,
        private val at: Path,
        private val afterList: (Path) -> Unit,
    ) : HeldFolder {
        override fun list(): List<String> = inner.list().also { afterList(at) }

        override fun child(name: String): HeldFolder = SwappingFolder(inner.child(name), Path(at, name), afterList)

        override fun remove(
            name: String,
            folder: Boolean,
        ) = inner.remove(name, folder)

        override fun close() = inner.close()
    }

    private companion object {
        /** Folders of 200 bytes each on either side of the move, so their sum passes PATH_MAX. */
        const val LEVELS = 12
    }
}
