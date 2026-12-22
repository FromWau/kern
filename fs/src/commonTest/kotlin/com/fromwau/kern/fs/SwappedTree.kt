package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A tree at [root] whose folder `a` another process swaps for a link to the folder `out` beside [root] and back, each
 * by renames. Everything in `out` is told from the tree by its name or its size.
 */
internal class SwappedTree(private val dir: Path) {
    val root: Path = dir / "root"
    private val a = root / "a"
    private val aside = dir / "aside"
    private val spareLink = dir / "link"

    init {
        createDirectoriesRaw(a / "b")
        createDirectoriesRaw(root / "z")
        createDirectoriesRaw(dir / "out" / "b")
        (a / "f").writeRaw("f")
        (a / "b" / "g").writeRaw("g")
        for (folder in listOf(dir / "out", dir / "out" / "b")) {
            for (name in listOf("f", "g", "secret")) (folder / name).writeRaw(OUTSIDE)
            createLink(folder / "secretlink", Path("secret"))?.let { throw it }
        }
        createLink(root / "toFile", Path("a", "f"))?.let { throw it }
        createLink(root / "z" / "toFolder", Path("..", "a", "b"))?.let { throw it }
        createLink(spareLink, Path("..", "out"))?.let { throw it }
    }

    var isLink = false
        private set

    fun swapForLink() {
        if (isLink) return
        fileCalls.move(a, aside)
        moveLink(spareLink, a)?.let { throw it }
        isLink = true
    }

    fun swapBack() {
        if (!isLink) return
        moveLink(a, spareLink)?.let { throw it }
        fileCalls.move(aside, a)
        isLink = false
    }

    /** Runs [block] with nothing at `a`. */
    fun <T> whileAbsent(block: () -> T): T {
        fileCalls.move(a, aside)
        return block().also { fileCalls.move(aside, a) }
    }

    /**
     * What a walk in [symlinks] mode through [lookups] tells or reads of `out`, which is nothing where it stays in the
     * tree.
     */
    fun outsideSeen(
        symlinks: Symlinks,
        lookups: WalkLookups,
    ): List<Any> {
        val steps = root.walkTopDownWith(lookups, symlinks).assertSuccess().toList()
        // A folder no link led to is walked before every linked one, so an `a` before `z` was entered as a folder.
        val order = steps.mapNotNull { ((it as? Result.Success)?.value as? WalkEntry.Folder)?.relative }
        val asFolder = Path("a") in order && order.indexOf(Path("a")) < order.indexOf(Path("z"))
        return steps.filter { step ->
            val relative = if (step is Result.Error) step.error.relative else step.assertSuccess().relative
            val entry = (step as? Result.Success)?.value
            val outside = relative.nameOrEmpty().toString().startsWith("secret") ||
                entry is WalkEntry.File && (entry.size == OUTSIDE.length.toLong() || entry.readText() == Ok(OUTSIDE))
            outside && (symlinks != Symlinks.Anywhere || asFolder && relative.startsWith(Path("a")))
        }
    }

    /**
     * Asserts that no walk through [hooked] tells anything of `out`, with `a` a link from any one call on a held folder
     * to one of the next, [lengths] calls later, in [symlinks] mode. Of [parts] tests that share the calls between them,
     * each within the time one may take, this is [part].
     */
    fun assertNeverLeft(
        symlinks: Symlinks,
        lengths: List<Int>,
        part: Int = 0,
        parts: Int = 1,
        hooked: (before: () -> Unit) -> WalkLookups,
    ) {
        var calls = 0
        assertEquals(emptyList(), outsideSeen(symlinks, hooked { calls++ }), "$symlinks")
        assertTrue(calls > parts, "only $calls calls")
        for (from in part..<calls step parts) {
            for (length in lengths) {
                var call = 0
                val seen = outsideSeen(
                    symlinks,
                    hooked {
                        if (call == from) swapForLink()
                        if (call == from + length) swapBack()
                        call++
                    },
                )
                swapBack()
                assertEquals(emptyList(), seen, "$symlinks, a link from call $from for $length")
            }
        }
    }

    companion object {
        const val OUTSIDE = "outside the tree"
    }
}
