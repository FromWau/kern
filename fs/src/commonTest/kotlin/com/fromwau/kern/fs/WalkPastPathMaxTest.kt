package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertError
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

    /** Makes `root/deep`, a short link through [dir]'s `hop` to a folder past PATH_MAX holding `f` and `inner/g`. */
    private fun linkPastPathMax(): Path {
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
        return deep
    }

    /** What a walk of [root] gives, each entry by its relative path. */
    private fun walked(
        symlinks: Symlinks,
        exclude: Set<Path> = emptySet(),
    ): List<Pair<Path, String?>> = root
        .walkTopDown(symlinks, exclude)
        .assertSuccess()
        .map { step ->
            when (step) {
                is Result.Success -> when (val entry = step.value) {
                    is WalkEntry.Skipped -> entry.relative to "skipped ${entry.why}"
                    else -> entry.relative to entry::class.simpleName
                }
                is Result.Error -> step.error.relative to "failed ${step.error.error.causeOrNull()}"
            }
        }
        .sortedBy { it.first.toString() }
        .toList()

    private fun FileError.causeOrNull(): SystemCause? = (this as? FileError.Inaccessible)?.cause

    @Test
    fun `under Anywhere a folder deeper than PATH_MAX reached by a short link is listed with its entries`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        val deep = linkPastPathMax()

        val expected = listOf(
            Path("deep") to "Folder",
            Path("deep", "f") to "File",
            Path("deep", "inner") to "Folder",
            Path("deep", "inner", "g") to "File",
        )
        assertEquals(expected, walked(Symlinks.Anywhere), "walked under $deep")
    }

    @Test
    fun `the real path of a short link to a folder past PATH_MAX is refused as too long`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)

        assertEquals(SystemCause.NameTooLong, linkPastPathMax().realPath().assertError<FileError.Inaccessible>().cause)
    }

    @Test
    fun `under Inside a link to a folder whose real path cannot be had is a failure and never followed`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        val _ = linkPastPathMax()

        assertEquals(listOf(Path("deep") to "failed NameTooLong"), walked(Symlinks.Inside))
    }

    @Test
    fun `with something excluded a link to a folder whose real path cannot be had is a failure and never followed`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        val _ = linkPastPathMax()

        assertEquals(listOf(Path("deep") to "failed NameTooLong"), walked(Symlinks.Anywhere, exclude = setOf(upper)))
    }
}
