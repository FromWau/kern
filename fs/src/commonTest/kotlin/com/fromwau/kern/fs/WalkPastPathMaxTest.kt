package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What a walk that follows links makes of a folder whose real path is longer than PATH_MAX, reached by a link. */
open class WalkPastPathMaxTest {
    /** What the walks look things up by, or null to skip them. */
    internal open val lookups: WalkLookups? = SystemLookups

    /**
     * [lookups] where a name in a folder past the limit is taken in any case, and a real path has each name as listed
     * with [tellsListedNames], else as asked for; null where there are none such.
     */
    internal open fun ignoringCase(tellsListedNames: Boolean): WalkLookups? = when {
        ignoresCaseIn(dir) -> lookups?.takeIf { it.tellsListedNames == tellsListedNames }
        foldersHeldOpen -> IgnoringCase(SystemLookups, tellsListedNames)
        else -> null
    }

    /** The limit in bytes on a path those take. */
    internal open val pathMax: Int get() = hostPathMaxBytes
    private val dir = newTempDir()
    private val root = dir / "root"
    private val upper = dir / "upper"
    private val lower = dir / "lower"
    private val links = TestLinks()
    private val name = "d".repeat(LONGEST_NAME_BYTES)
    private val levels = foldersUnderPathMax(upper, name, pathMax)

    /** Where [lower] is moved to, below [upper]'s own folders, so its real path passes PATH_MAX. */
    private val lowerMoved = chain(upper) / "lower"

    private fun chain(from: Path): Path = (1..levels).fold(from) { path, _ -> path / name }

    @AfterTest
    fun cleanUp() {
        if (followedExists(lowerMoved)) fileCalls.move(lowerMoved, lower)
        links.removeAll()
        dir.deleteTree()
    }

    /**
     * Makes [link] a short link through [dir]'s `hop` to a folder past PATH_MAX that holds `f`, `inner/g` and what
     * [fill] makes in it.
     */
    private fun linkPastPathMax(
        link: Path = root / "deep",
        fill: (deepest: Path) -> Unit = {},
    ): Path {
        makeChain(upper, name, levels)
        val deepest = makeChain(lower, name, levels)
        createDirectoriesRaw(deepest / "inner")
        (deepest / "f").writeRaw("f")
        (deepest / "inner" / "g").writeRaw("g")
        fill(deepest)
        // Each path handed to the system stays short: the move names both ends by paths under PATH_MAX.
        fileCalls.move(lower, lowerMoved)
        val hop = links.make(dir / "hop", chain(upper))
        createDirectoriesRaw(link.folderOrDot())
        links.make(link, hop / "lower" / Path(name, *Array(levels - 1) { name }))
        assertTrue((chain(lowerMoved).toString()).encodeToByteArray().size > pathMax)
        return link
    }

    /** What a walk of [root] gives, each entry by its relative path. */
    private fun walked(
        symlinks: Symlinks,
        exclude: Set<Path> = emptySet(),
        from: Path = root,
        through: WalkLookups = checkNotNull(lookups),
        change: (Path) -> Unit = {},
    ): List<Pair<Path, String?>> = from
        .walkTopDownWith(through, symlinks, exclude)
        .assertSuccess()
        .take(MOST_STEPS)
        .onEach { step -> (step as? Result.Success)?.let { change(it.value.relative) } }
        .map { step ->
            when (step) {
                is Result.Success -> when (val entry = step.value) {
                    is WalkEntry.Skipped -> entry.relative to "skipped ${entry.why}"
                    is WalkEntry.File -> entry.relative to "File ${entry.size}"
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
        if (lookups == null) return println(NO_PAST_LIMIT)
        val deep = linkPastPathMax()

        val expected = listOf(
            Path("deep") to "Folder",
            Path("deep", "f") to "File 1",
            Path("deep", "inner") to "Folder",
            Path("deep", "inner", "g") to "File 1",
        )
        assertEquals(expected, walked(Symlinks.Anywhere), "walked under $deep")
    }

    @Test
    fun `the real path of a short link to a folder past PATH_MAX is told on Windows and else refused as too long`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        if (lookups == null) return println(NO_PAST_LIMIT)
        if (pathMax != hostPathMaxBytes) return println("skipped: this limit is not the system's")
        val upperThere = dir.realPath().assertSuccess() / "upper"

        val real = linkPastPathMax().realPath()

        // Windows takes a path of up to 32,767 units, and its real path is spelled without the `\\?\` it is asked by.
        if (testHostOs == HostOs.Windows) return assertEquals(Ok(chain(chain(upperThere) / "lower")), real)
        assertEquals(SystemCause.NameTooLong, real.assertError<FileError.Inaccessible>().cause)
    }

    @Test
    fun `under Inside a link to a folder past PATH_MAX outside the root is passed over`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        if (lookups == null) return println(NO_PAST_LIMIT)
        val _ = linkPastPathMax()

        assertEquals(listOf(Path("deep") to "skipped LeadsOutside"), walked(Symlinks.Inside))
    }

    @Test
    fun `under Inside a link to a folder past PATH_MAX inside the root is already walked or followed`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        if (lookups == null) return println(NO_PAST_LIMIT)
        val _ = linkPastPathMax(link = root / "deep") { deepest -> links.make(deepest / "back", Path("inner")) }

        val seen = walked(Symlinks.Inside, from = root / "deep")

        assertEquals("skipped AlreadyEntered(firstRelative=inner)", seen.toMap()[Path("back")])
    }

    @Test
    fun `a folder past PATH_MAX below an excluded one is excluded and one below another is walked`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        if (lookups == null) return println(NO_PAST_LIMIT)
        val _ = linkPastPathMax()
        createDirectoriesRaw(dir / "other")

        assertEquals(listOf(Path("deep") to "skipped Excluded"), walked(Symlinks.Anywhere, exclude = setOf(upper)))
        assertEquals("File 1", walked(Symlinks.Anywhere, exclude = setOf(dir / "other")).toMap()[Path("deep", "f")])
    }

    @Test
    fun `in a folder past PATH_MAX a link that spells what is excluded in another case is excluded`() =
        assertOtherCaseExcluded(tellsListedNames = false, fromDeep = false)

    @Test
    fun `below a root past PATH_MAX a link that spells what is excluded in another case is excluded`() =
        assertOtherCaseExcluded(tellsListedNames = false, fromDeep = true)

    @Test
    fun `where real paths are as listed a link past PATH_MAX that spells what is excluded otherwise is excluded`() =
        assertOtherCaseExcluded(tellsListedNames = true, fromDeep = false)

    @Test
    fun `where real paths are as listed a link below a root past PATH_MAX that spells it otherwise is excluded`() =
        assertOtherCaseExcluded(tellsListedNames = true, fromDeep = true)

    private fun assertOtherCaseExcluded(
        tellsListedNames: Boolean,
        fromDeep: Boolean,
    ) {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        val lookups = ignoringCase(tellsListedNames) ?: return println("skipped: no name is taken in another case here")
        createDirectoriesRaw(dir / "short" / "Kept")
        (dir / "short" / "Other").writeRaw("other")
        val deep = linkPastPathMax { deepest ->
            (deepest / "Secret").writeRaw("secret")
            (deepest / "Café").writeRaw("café")
            links.make(deepest / "l1", Path("secret"))
            links.make(deepest / "l2", Path("CAFÉ"))
            links.make(deepest / "l3", dir / "short" / "other")
            links.make(deepest / "l4", dir / "short" / "kept")
            links.make(deepest / "l5", Path("INNER"))
            links.make(deepest / "inner" / "l6", Path("..", "secret"))
        }
        val excluded = setOf(deep / "Secret", deep / "Café", dir / "short" / "Other", dir / "short" / "Kept")

        val from = if (fromDeep) deep else root

        val seen = walked(Symlinks.Anywhere, excluded, from, lookups)
            .associate { (val path = first, val what = second) -> path.nameOrEmpty().toString() to what }

        val left = listOf("Secret", "Café", "l1", "l2", "l3", "l4", "l6").associateWith { seen[it] }
        assertEquals(left.mapValues { "skipped Excluded" }, left)
        assertTrue(checkNotNull(seen["l5"]).startsWith("skipped AlreadyEntered"), "${seen["l5"]}")
        assertEquals("File 1", seen["f"])
    }

    @Test
    fun `below a root past PATH_MAX a folder and a file are excluded by their real place`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        if (lookups == null) return println(NO_PAST_LIMIT)
        val deep = linkPastPathMax()
        val expected = listOf(Path("f") to "skipped Excluded", Path("inner") to "skipped Excluded")

        for (symlinks in listOf(Symlinks.Inside, Symlinks.Anywhere, Symlinks.NoLinks)) {
            assertEquals(expected, walked(symlinks, setOf(deep / "f", deep / "inner"), from = deep), "$symlinks")
        }
    }

    @Test
    fun `below a root past PATH_MAX a folder whose folder above is swapped for a link is Changed`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        if (lookups == null) return println(NO_PAST_LIMIT)
        val deep = linkPastPathMax { deepest ->
            createDirectoriesRaw(deepest / "r" / "a" / "b")
            (deepest / "r" / "a" / "b" / "ok").writeRaw("ok")
            createDirectoriesRaw(deepest / "out" / "b")
            (deepest / "out" / "b" / "secret").writeRaw("secret")
        }
        val a = chain(lower) / "r" / "a"

        for (symlinks in listOf(Symlinks.Inside, Symlinks.NoLinks, Symlinks.AsLinks)) {
            val seen = walked(symlinks, from = deep / "r") { relative ->
                if (relative == Path("a")) {
                    inReach {
                        fileCalls.move(a, a.folderOrDot() / "a.old")
                        links.make(a, Path("..", "out"))
                    }
                }
            }
            inReach {
                a.delete().assertSuccess()
                fileCalls.move(a.folderOrDot() / "a.old", a)
            }

            assertEquals(listOf(Path("a") to "Folder", Path("a", "b") to "skipped Changed"), seen, "$symlinks")
        }
    }

    /** Runs [change] with the folder past PATH_MAX back at [lower], since Apple changes nothing by the short link. */
    private fun inReach(change: () -> Unit) {
        fileCalls.move(lowerMoved, lower)
        change()
        fileCalls.move(lower, lowerMoved)
    }

    @Test
    fun `a link in a folder past PATH_MAX is read from where the folder really is`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        if (lookups == null) return println(NO_PAST_LIMIT)
        val _ = linkPastPathMax { deepest ->
            (deepest / ".." / "s").writeRaw("real")
            links.make(deepest / "x", Path("..", "s"))
            links.make(deepest / "u1", Path("."))
        }
        (root / "s").writeRaw("an unrelated s here")

        val seen = walked(Symlinks.Anywhere).toMap()

        assertEquals("File 4", seen[Path("deep", "x")])
        assertEquals("skipped AlreadyEntered(firstRelative=deep)", seen[Path("deep", "u1")])
    }

    @Test
    fun `links in a folder past PATH_MAX back to it are entered once`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        if (lookups == null) return println(NO_PAST_LIMIT)
        val deep = root / "deep"
        val _ = linkPastPathMax(deep) { deepest ->
            links.make(deepest / "back1", deep)
            links.make(deepest / "back2", deep)
        }

        val seen = walked(Symlinks.Anywhere).toMap()

        assertEquals("skipped AlreadyEntered(firstRelative=deep)", seen[Path("deep", "back1")])
        assertEquals("skipped AlreadyEntered(firstRelative=deep)", seen[Path("deep", "back2")])
        assertEquals(6, seen.size)
    }

    @Test
    fun `a folder whose real path passes PATH_MAX below a root that has one is walked`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        if (lookups == null) return println(NO_PAST_LIMIT)
        makeChain(upper, name, levels)
        (makeChain(lower, name, levels) / "f").writeRaw("f")
        fileCalls.move(lower, lowerMoved)
        // Every path walked is short of the limit by the names before this link.
        val short = links.make(dir / "s", chain(upper))

        for (symlinks in Symlinks.entries) {
            val seen = walked(symlinks, from = short)
            assertEquals("File 1", seen.last().second, "$symlinks: ${seen.map { it.second }}")
            assertEquals(levels + 2, seen.size, "$symlinks")
        }
    }

    @Test
    fun `a mirror under Anywhere copies a folder past PATH_MAX that a short link leads to`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        if (lookups == null) return println(NO_PAST_LIMIT)
        val _ = linkPastPathMax()
        val target = dir / "target"

        val report = target.writer().assertSuccess()
            .use { root.mirrorTo(it, symlinks = Symlinks.Anywhere) }
            .assertSuccess()

        assertEquals(emptyList(), report.failures)
        assertEquals("f", (target / "deep" / "f").readRaw())
        assertEquals("g", (target / "deep" / "inner" / "g").readRaw())
    }

    @Test
    fun `below a root past PATH_MAX a folder swapped for a link once listed has its entries looked up as listed`() {
        if (!foldersHeldOpen) return println(NO_FOLDER_HELD)
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        if (lookups == null) return println(NO_PAST_LIMIT)
        val deep = linkPastPathMax { deepest ->
            createDirectoriesRaw(deepest / "out")
            (deepest / "out" / "g").writeRaw("secret")
        }
        val change = {
            inReach {
                fileCalls.move(chain(lower) / "inner", chain(lower) / "inner.old")
                val _ = links.make(chain(lower) / "inner", Path("out"))
            }
        }

        val walked = changing(HeldCall.StatusOf, { it.nameOrEmpty() == OsString("g") }, change) { lookups ->
            deep.walkTopDownWith(lookups, Symlinks.NoLinks).assertSuccess().toList()
        }

        val file = walked.firstNotNullOf { step ->
            ((step as? Result.Success)?.value as? WalkEntry.File)?.takeIf { it.path == deep / "inner" / "g" }
        }
        assertEquals(1L, file.size)
    }

    private companion object {
        const val NO_PAST_LIMIT = "skipped: no folder can be held open here for a walk by paths"

        /** More than any walk here takes, so one that goes round ends. */
        const val MOST_STEPS = 200
    }
}
