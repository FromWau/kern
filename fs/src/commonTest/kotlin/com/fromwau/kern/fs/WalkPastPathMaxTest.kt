package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What a walk that follows links makes of a folder whose real path is longer than PATH_MAX, reached by a link. */
class WalkPastPathMaxTest {
    private val dir = newTempDir()
    private val root = dir / "root"
    private val upper = dir / "upper"
    private val lower = dir / "lower"
    private val links = TestLinks()
    private val name = "d".repeat(200)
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

    @Test
    fun `under Anywhere a folder deeper than PATH_MAX reached by a short link is listed with its entries`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        createDirectoriesRaw(chain(upper))
        val deepest = chain(lower)
        createDirectoriesRaw(deepest / "inner")
        (deepest / "f").writeRaw("f")
        (deepest / "inner" / "g").writeRaw("g")
        // Each path handed to the system stays short: the move names both ends by paths under PATH_MAX.
        fileCalls.move(lower, lowerMoved)
        val hop = links.make(dir / "hop", chain(upper))
        createDirectoriesRaw(root)
        val deep = links.make(root / "deep", Path("..", hop.nameOrEmpty().toString(), "lower", *Array(levels) { name }))
        assertTrue((chain(lowerMoved).toString()).encodeToByteArray().size > hostPathMaxBytes)

        val walked = root.walkTopDown(Symlinks.Anywhere).assertSuccess().toList()

        val seen = walked.map { step ->
            when (step) {
                is Result.Success -> when (val entry = step.value) {
                    is WalkEntry.Skipped -> entry.relative to "skipped ${entry.why}"
                    else -> entry.relative to entry::class.simpleName
                }
                is Result.Error -> step.error.relative to "failed ${step.error.error}"
            }
        }
        val expected = listOf(
            Path("deep") to "Folder",
            Path("deep", "f") to "File",
            Path("deep", "inner") to "Folder",
            Path("deep", "inner", "g") to "File",
        )
        assertEquals(
            expected.sortedBy { it.toString() },
            seen.sortedBy { it.toString() },
            "walked under $deep",
        )
    }
}
