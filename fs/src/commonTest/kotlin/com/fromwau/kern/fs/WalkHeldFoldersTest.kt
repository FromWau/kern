package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** What a walk that holds its folders open makes of one that changes between its look at it and its listing. */
class WalkHeldFoldersTest {
    private val dir = newTempDir()
    private val root = dir / "root"
    private val sub = root / "sub"
    private val links = TestLinks()

    init {
        createDirectoriesRaw(sub / "inner")
        (sub / "x").writeRaw("abc")
        (sub / "inner" / "y").writeRaw("y")
    }

    @AfterTest
    fun cleanUp() {
        links.removeAll()
        dir.deleteTree()
    }

    private fun walk(
        symlinks: Symlinks,
        lookups: WalkLookups,
        exclude: Set<Path> = emptySet(),
    ): List<Result<WalkEntry, WalkFailure>> =
        root.walkTopDownWith(lookups, symlinks, exclude).assertSuccess().toList()

    /** The lookups with [change] made once, before the first [call] at [path]. */
    private fun changing(
        call: HeldCall,
        path: Path,
        change: () -> Unit,
    ): WalkLookups {
        var changed = false
        return HookedFolders(before = { made, at ->
            if (made == call && at == path && !changed) {
                changed = true
                change()
            }
        })
    }

    /** What a walk makes of `sub`, changed by [change] once looked at and before it is opened, in every mode. */
    private fun assertOpenedAs(
        why: WalkSkip,
        change: () -> Unit,
    ) {
        if (!foldersHeldOpen) return println(NO_FOLDER_HELD)

        for (symlinks in Symlinks.entries) {
            val walked = walk(symlinks, changing(HeldCall.Open, sub, change))

            assertEquals(listOf(Ok(WalkEntry.Skipped(sub, Path("sub"), why))), walked, "$symlinks")
            assertEquals(emptyList(), heldOpenAtOrBelow(dir).orEmpty(), "still open after the walk")
            sub.deleteTree()
            createDirectoriesRaw(sub)
        }
    }

    @Test
    fun `a folder removed before it is opened is Gone`() = assertOpenedAs(WalkSkip.Gone) { sub.deleteTree() }

    @Test
    fun `a folder swapped for a file before it is opened is Changed`() = assertOpenedAs(WalkSkip.Changed) {
        sub.deleteTree()
        sub.writeRaw("x")
    }

    @Test
    fun `another folder at the name by the time it is opened is walked`() {
        if (!foldersHeldOpen) return println(NO_FOLDER_HELD)
        for (symlinks in Symlinks.entries) {
            val lookups = changing(HeldCall.Open, sub) {
                sub.deleteTree()
                createDirectoriesRaw(sub / "another")
            }

            val walked = walk(symlinks, lookups).map { it.assertSuccess().relative }

            assertEquals(listOf(Path("sub"), Path("sub", "another")), walked, "$symlinks")
            sub.deleteTree()
            createDirectoriesRaw(sub)
        }
    }

    @Test
    fun `a quiet tree whose folders get a new number at each lookup is walked and read whole`() {
        if (!foldersHeldOpen) return println(NO_FOLDER_HELD)
        links.make(sub / "in", Path("inner"))
        links.make(root / "file", Path("sub", "inner", "y"))
        for (place in listOf({ path: Path? -> path }, noPlaceBelow(dir))) {
            for (symlinks in Symlinks.entries) {
                val walked = walk(symlinks, UnstableNumbers(place))

                assertEquals(walk(symlinks, SystemLookups), walked, "$symlinks")
                val files = walked.mapNotNull { it.assertSuccess() as? WalkEntry.File }
                assertEquals(files.map { it.path.readRaw() }, files.map { it.readText().assertSuccess() }, "$symlinks")
            }
        }
    }

    @Test
    fun `a link the system says is none is Changed though it is one again`() {
        if (!foldersHeldOpen) return println(NO_FOLDER_HELD)
        val link = links.make(root / "link", Path("sub", "x"))
        val noLink = HookedFolders(before = { call, at ->
            if (call == HeldCall.ReadLink && at == link) {
                throw OsCallFailure(SystemCause.InvalidInput, at, "not a link", Errno.EINVAL.valueHere())
            }
        })

        for (symlinks in listOf(Symlinks.Inside, Symlinks.Anywhere, Symlinks.AsLinks)) {
            val step = walk(symlinks, noLink).single { (it as? Result.Success)?.value?.path == link }

            assertEquals(Ok(WalkEntry.Skipped(link, Path("link"), WalkSkip.Changed)), step, "$symlinks")
        }
    }

    @Test
    fun `a root the system tells no place for below a folder that may only be searched is walked`() {
        if (!foldersHeldOpen) return println(NO_FOLDER_HELD)
        val expected = walk(Symlinks.Inside, SystemLookups)
        val unnamed = HookedFolders(place = noPlaceBelow(dir))

        dir.withMode(0b001_001_001, stillWorks = { dir.list() is Result.Success }) {
            assertEquals(expected, walk(Symlinks.Inside, unnamed))
        }
    }

    @Test
    fun `a link through a folder that may only be searched is followed`() {
        val closed = dir / "closed"
        createDirectoriesRaw(closed / "in")
        (closed / "in" / "f").writeRaw("f")
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        links.make(root / "to", Path("..", "closed", "in"))
        links.make(root / "toFile", Path("..", "closed", "in", "f"))

        closed.withMode(0b001_001_001, stillWorks = { closed.list() is Result.Success }) {
            val walked = walk(Symlinks.Anywhere, SystemLookups).map { it.assertSuccess() }

            val files = walked.filterIsInstance<WalkEntry.File>()
                .filter { it.viaLink || it.path.startsWith(root / "to") }
            assertEquals(setOf(Path("to", "f"), Path("toFile")), files.map { it.relative }.toSet())
            assertEquals(setOf("f"), files.map { it.readText().assertSuccess() }.toSet())
        }
    }

    @Test
    fun `a folder reached only through a link by its turn is Changed though it is the same folder`() {
        if (!foldersHeldOpen) return println(NO_FOLDER_HELD)
        for (symlinks in Symlinks.entries) {
            val lookups = changing(HeldCall.Open, sub / "inner") {
                fileCalls.move(sub, dir / "moved")
                links.make(sub, Path("..", "moved"))
            }

            val last = walk(symlinks, lookups).last()

            val changed = WalkEntry.Skipped(sub / "inner", Path("sub", "inner"), WalkSkip.Changed)
            assertEquals(Ok(changed), last, "$symlinks")
            links.removeAll()
            fileCalls.move(dir / "moved", sub)
        }
    }

    @Test
    fun `a folder swapped for a link while its entries are looked up has them looked up as listed`() {
        if (!foldersHeldOpen) return println(NO_FOLDER_HELD)
        createDirectoriesRaw(dir / "out")
        (dir / "out" / "x").writeRaw("longer")
        val lookups = changing(HeldCall.StatusOf, sub / "x") {
            fileCalls.move(sub, dir / "sub.old")
            links.make(sub, Path("..", "out"))
        }

        val file = walk(Symlinks.AsLinks, lookups).firstNotNullOf { (it as? Result.Success)?.value as? WalkEntry.File }

        assertEquals(sub / "x" to 3L, file.path to file.size)
    }

    @Test
    fun `a waiting link whose folder is swapped by its turn is Changed`() {
        if (!foldersHeldOpen) return println(NO_FOLDER_HELD)
        val link = links.make(sub / "link", Path("inner"))
        val steps = root.walkTopDown().assertSuccess().iterator()
        val seen = mutableListOf<Result<WalkEntry, WalkFailure>>()
        while (steps.hasNext()) {
            seen += steps.next()
            if (seen.last().assertSuccess().relative == Path("sub", "inner", "y")) {
                fileCalls.move(sub, dir / "sub.old")
                createDirectoriesRaw(sub)
            }
        }

        assertEquals(Ok(WalkEntry.Skipped(link, Path("sub", "link"), WalkSkip.Changed)), seen.last())
        fileCalls.move(dir / "sub.old" / "link", sub / "link")
    }

    @Test
    fun `a walk whose system tells no place walks as one whose does`() {
        if (!foldersHeldOpen) return println(NO_FOLDER_HELD)
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        createDirectoriesRaw(dir / "out" / "deep")
        (dir / "out" / "deep" / "o").writeRaw("o")
        links.make(sub / "in", Path("inner", "y"))
        links.make(sub / "up", Path(".."))
        links.make(sub / "out", dir / "out")
        links.make(sub / "file", Path("..", "..", "out", "deep", "o"))
        links.make(sub / "chain", Path("out", "deep"))
        links.make(sub / "none", Path("missing", "x"))
        val unnamed = HookedFolders(place = noPlaceBelow(dir))

        for (symlinks in Symlinks.entries) {
            for (exclude in listOf(emptySet(), setOf(sub / "inner"), setOf(dir / "out" / "deep"))) {
                val expected = walk(symlinks, SystemLookups, exclude)
                assertEquals(expected, walk(symlinks, unnamed, exclude), "$symlinks without $exclude")
                assertEquals(expected, walk(symlinks, ByPathLookups, exclude), "$symlinks by path without $exclude")
            }
        }
    }

    @Test
    fun `a folder whose place cannot be worked out for want of permission fails for that`() {
        if (!foldersHeldOpen) return println(NO_FOLDER_HELD)
        val denied = object : WalkLookups by SystemLookups {
            override fun openFolder(
                path: Path,
                followLast: Boolean,
                toList: Boolean,
            ): OpenFolder? = SystemLookups.openFolder(path, followLast, toList)?.let { Unplaced(it) }
        }

        val failure = assertIs<Result.Error<WalkFailure>>(walk(Symlinks.Inside, denied).single()).error

        assertEquals(SystemCause.Denied, assertIs<FileError.Inaccessible>(failure.error).cause)
    }

    /** A folder the system tells no place for and that lets no other be opened from it. */
    private class Unplaced(private val folder: OpenFolder) : OpenFolder by folder {
        override fun placeOrNull(): Path? = null

        override fun open(
            path: Path,
            followLast: Boolean,
            toList: Boolean,
        ): OpenFolder = throw OsCallFailure(SystemCause.Denied, path, "denied")
    }

    private object ByPathLookups : WalkLookups by SystemLookups {
        override fun openFolder(
            path: Path,
            followLast: Boolean,
            toList: Boolean,
        ): OpenFolder? = null
    }
}
