package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.map
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** What a mirror copies when its source changes between the walk that planned the copy and the copy. */
class MirrorSwappedSourceTest {
    private val dir = newTempDir()
    private val dst = dir / "dst"

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    /** Mirrors [root] in [symlinks] mode with [change] made once the run is planned and before anything is copied. */
    private fun mirrored(
        root: Path,
        symlinks: Symlinks,
        ownCopy: Boolean,
        change: () -> Unit,
    ): MirrorReport {
        createDirectoriesRaw(dst)
        (dst / "stale").writeRaw("stale")
        val approve: (RemovalPlan) -> List<Removal> = { plan -> change().let { plan.removals } }
        return dst.writer().assertSuccess().use { out ->
            if (!ownCopy) return root.mirrorTo(out, symlinks, approveRemovals = approve).assertSuccess()
            root.mirrorTo(out, symlinks, approveRemovals = approve) { source, into, name ->
                val copied: EmptyResult<FileError> = when (val text = source.readText()) {
                    is Result.Success -> into.writeText(name, text.value).map { }
                    is Result.Error -> text
                }
                copied
            }.assertSuccess()
        }
    }

    private fun copies(): Map<Path, String> = dst.walkTopDown(Symlinks.NoLinks).assertSuccess()
        .mapNotNull { it.assertSuccess() as? WalkEntry.File }
        .associate { it.relative to it.path.readRaw() }

    @Test
    fun `a source folder swapped for a link out once planned is not copied through`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        for (symlinks in listOf(Symlinks.Inside, Symlinks.AsLinks, Symlinks.NoLinks)) {
            for (ownCopy in listOf(false, true)) {
                val case = newTempDir()
                val tree = SwappedTree(case)

                val report = mirrored(tree.root, symlinks, ownCopy) { tree.swapForLink() }

                assertEquals(emptyMap(), copies(), "$symlinks, own copy $ownCopy")
                val failed = report.failures.associate { it.relative to it.error }
                val a = tree.root / "a"
                assertEquals<Any?>(FileError.FolderReplaced(a), failed[Path("a", "f")], "$symlinks")
                assertEquals<Any?>(FileError.FolderReplaced(a / "b"), failed[Path("a", "b", "g")], "$symlinks")
                assertFalse(report.isClean, "$symlinks")
                tree.swapBack()
                case.deleteTree()
                dst.deleteTree()
            }
        }
    }

    @Test
    fun `a source file swapped for a link once planned is a failure and one gone too`() {
        val root = dir / "root"
        createDirectoriesRaw(root / "sub")
        val swapped = (root / "sub" / "swapped").writeRaw("swapped")
        val gone = (root / "sub" / "gone").writeRaw("gone")
        (root / "sub" / "x").writeRaw("x")

        val report = mirrored(root, Symlinks.Inside, ownCopy = false) {
            fileCalls.delete(swapped, mustExist = true)
            fileCalls.delete(gone, mustExist = true)
            createLink(swapped, Path("x"))?.let { throw it }
        }

        assertEquals(mapOf(Path("sub", "x") to "x"), copies())
        val expected = mapOf(
            Path("sub", "gone") to FileError.NotFound(gone),
            Path("sub", "swapped") to FileError.NotRegularFile(swapped, FileType.Symlink),
        )
        assertEquals<Map<Path, FileError>>(expected, report.failures.associate { it.relative to it.error })
        deleteLink(swapped)?.let { throw it }
    }

    @Test
    fun `a link pointed out of the source once planned is not copied from there`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        val root = dir / "root"
        createDirectoriesRaw(root)
        (root / "x").writeRaw("x")
        val out = (dir / "out").writeRaw("outside")
        val link = root / "link"
        createLink(link, Path("x"))?.let { throw it }

        val _ = mirrored(root, Symlinks.Inside, ownCopy = false) {
            deleteLink(link)?.let { throw it }
            createLink(link, out)?.let { throw it }
        }

        assertEquals("x", copies()[Path("x")])
        assertEquals(false, copies().containsValue("outside"))
        deleteLink(link)?.let { throw it }
    }
}
