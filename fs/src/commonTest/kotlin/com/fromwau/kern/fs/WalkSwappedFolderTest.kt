package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** What a walk tells of a folder outside its root when a folder in it is swapped for a link there and back. */
class WalkSwappedFolderTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    /** The file system's lookups, but none that holds a folder. */
    private open class ByPath : WalkLookups by SystemLookups {
        override fun openFolder(
            path: Path,
            followLast: Boolean,
            toList: Boolean,
        ): OpenFolder? = null
    }

    @Test
    fun `a folder that is a link only while it is resolved and listed is never listed there`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        val tree = SwappedTree(dir)
        val a = tree.root / "a"
        val lookups = object : ByPath() {
            private fun <T> asLink(
                path: Path,
                look: () -> T,
            ): T {
                if (path != a) return look()
                tree.swapForLink()
                return look().also { tree.swapBack() }
            }

            override fun realOrNull(path: Path) = asLink(path) { SystemLookups.realOrNull(path) }

            override fun list(path: Path) = asLink(path) { SystemLookups.list(path) }
        }

        for (symlinks in Symlinks.entries) {
            assertEquals(emptyList(), tree.outsideSeen(symlinks, lookups), "$symlinks")
        }
    }

    @Test
    fun `a folder absent while it is resolved again and a link after has nothing looked up through the link`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        val tree = SwappedTree(dir)
        val a = tree.root / "a"
        for (symlinks in Symlinks.entries) {
            var resolved = 0
            val lookups = object : ByPath() {
                override fun realOrNull(path: Path): Path? {
                    if (path != a || ++resolved != 2) return SystemLookups.realOrNull(path)
                    return tree.whileAbsent { SystemLookups.realOrNull(path) }
                }

                override fun ownInfo(path: Path): Result<FileInfo, FileError.LookupError> {
                    if (path.startsWith(a) && path != a) tree.swapForLink()
                    return SystemLookups.ownInfo(path)
                }
            }

            assertEquals(emptyList(), tree.outsideSeen(symlinks, lookups), "$symlinks")
            tree.swapBack()
        }
    }

    @Test
    fun `a file whose folder is a link before or while it is opened by its path is not read there`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        val tree = SwappedTree(dir)
        val f = tree.root / "a" / "f"
        val toFile = tree.root / "toFile"
        var swapAfter = -1
        val lookups = object : ByPath() {
            override fun realPath(path: Path) = SystemLookups.realPath(path).also {
                if ((path == f || path == toFile) && swapAfter-- == 0) tree.swapForLink()
            }
        }
        val files = tree.root.walkTopDownWith(lookups, Symlinks.Inside).assertSuccess()
            .mapNotNull { it.assertSuccess() as? WalkEntry.File }.filter { it.path == f || it.path == toFile }.toList()
        assertEquals(setOf(f, toFile), files.map { it.path }.toSet())

        for (file in files) {
            assertEquals(Ok("f"), file.readText(), "${file.relative} while nothing is swapped")
            swapAfter = 0
            assertEquals(Err(FileError.FolderReplaced(tree.realRoot(file) / "a")), file.readText(), "${file.relative}")
            assertEquals(Err(FileError.FolderReplaced(tree.realRoot(file) / "a")), file.readText(), "${file.relative}")
            tree.swapBack()
        }
    }

    @Test
    fun `a root that is a file is not read through a link put there since`() {
        val root = (dir / "file").writeRaw("file")
        val out = (dir / "out").writeRaw("outside")
        val file = root.walkTopDown().assertSuccess().single().assertSuccess() as WalkEntry.File
        assertEquals(Ok("file"), file.readText())

        fileCalls.delete(root, mustExist = true)
        createLink(root, Path("out"))?.let { throw it }

        assertEquals(Err(FileError.NotRegularFile(root, FileType.Symlink)), file.readText())
        val linked = root.walkTopDown().assertSuccess().single().assertSuccess() as WalkEntry.File
        assertEquals(Ok(out.readRaw()), linked.readText())
        deleteLink(root)?.let { throw it }
    }

    @Test
    fun `a root that is a file is asked if a link before and after it is opened`() {
        val root = (dir / "file").writeRaw("file")
        val answers = ArrayDeque<Boolean>()
        val lookups = object : ByPath() {
            override fun isLink(path: Path) = answers.removeFirstOrNull() ?: SystemLookups.isLink(path)
        }
        val file = root.walkTopDownWith(lookups).assertSuccess().single().assertSuccess() as WalkEntry.File
        assertEquals(Ok("file"), file.readText())

        for (seen in listOf(listOf(true), listOf(false, true))) {
            answers += seen
            assertEquals(Err(FileError.NotRegularFile(root, FileType.Symlink)), file.readText(), "$seen")
        }
    }

    @Test
    fun `a file whose folder moved is gone and one whose folder is another by now is read there`() {
        val folder = dir / "root" / "a"
        createDirectoriesRaw(folder)
        (folder / "f").writeRaw("f")
        val file = (dir / "root").walkTopDown().assertSuccess().firstNotNullOf { it.assertSuccess() as? WalkEntry.File }

        fileCalls.move(folder, dir / "moved")
        assertEquals(Err(FileError.NotFound(folder / "f")), file.readText())

        createDirectoriesRaw(folder)
        (folder / "f").writeRaw("another")
        assertEquals(Ok("another"), file.readText())
    }

    @Test
    fun `a root given by a link that leads elsewhere by the iteration is walked by the names listed before`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        for ((val folder = first, val name = second) in listOf("v1" to "one", "v2" to "two")) {
            createDirectoriesRaw(dir / folder)
            (dir / folder / name).writeRaw(name)
        }
        val root = dir / "cur"
        createLink(root, Path("v1"))?.let { throw it }
        val walk = root.walkTopDown().assertSuccess()
        deleteLink(root)?.let { throw it }
        createLink(root, Path("v2"))?.let { throw it }

        val first = walk.toList()
        val second = walk.map { it.assertSuccess().relative }.toList()

        assertEquals(listOf(Ok(WalkEntry.Skipped(root / "one", Path("one"), WalkSkip.Gone))), first)
        assertEquals(listOf(Path("two")), second)
        deleteLink(root)?.let { throw it }
    }

    /** The root as an error spells it: a link's file is named by where the link led, which is a real path. */
    private fun SwappedTree.realRoot(file: WalkEntry.File): Path =
        if (file.viaLink) root.realPath().assertSuccess() else root

    /** Asserts that no walk in [symlinks] mode that holds folders leaves the tree by a link there for [lengths] calls. */
    private fun assertHeldNeverLeft(
        symlinks: Symlinks,
        lengths: List<Int>,
    ) {
        if (!foldersHeldOpen) return println(NO_FOLDER_HELD)
        SwappedTree(dir).assertNeverLeft(symlinks, lengths) { before -> HookedFolders(before = { _, _ -> before() }) }
    }

    @Test
    fun `under NoLinks a folder swapped for a link at any call is never left`() =
        assertHeldNeverLeft(Symlinks.NoLinks, SHORT_SWAPS + LONG_SWAPS)

    @Test
    fun `under AsLinks a folder swapped for a link at any call is never left`() =
        assertHeldNeverLeft(Symlinks.AsLinks, SHORT_SWAPS + LONG_SWAPS)

    @Test
    fun `under Inside a folder swapped for a link at any call for a few calls is never left`() =
        assertHeldNeverLeft(Symlinks.Inside, SHORT_SWAPS)

    @Test
    fun `under Inside a folder swapped for a link at any call for many calls is never left`() =
        assertHeldNeverLeft(Symlinks.Inside, LONG_SWAPS)

    @Test
    fun `under Anywhere a folder swapped for a link at any call for a few calls is never left`() =
        assertHeldNeverLeft(Symlinks.Anywhere, SHORT_SWAPS)

    @Test
    fun `under Anywhere a folder swapped for a link at any call for many calls is never left`() =
        assertHeldNeverLeft(Symlinks.Anywhere, LONG_SWAPS)

    /** Asserts the same for [part] of three of the calls of a walk whose places the system does not tell. */
    private fun assertUnnamedNeverLeft(part: Int) {
        if (!foldersHeldOpen) return println(NO_FOLDER_HELD)
        SwappedTree(dir).assertNeverLeft(Symlinks.Inside, listOf(2), part, parts = 3) { before ->
            HookedFolders(before = { _, _ -> before() }, place = noPlaceBelow(dir))
        }
    }

    @Test
    fun `a folder swapped for a link at every third call is never left where the system tells no place`() =
        assertUnnamedNeverLeft(part = 0)

    @Test
    fun `a folder swapped for a link at every third call from the second is never left where no place is told`() =
        assertUnnamedNeverLeft(part = 1)

    @Test
    fun `a folder swapped for a link at every third call from the third is never left where no place is told`() =
        assertUnnamedNeverLeft(part = 2)

    private companion object {
        /** For how many calls a folder is a link. */
        val SHORT_SWAPS = listOf(1, 2, 3)
        val LONG_SWAPS = listOf(5, 8, 1000)
    }
}
