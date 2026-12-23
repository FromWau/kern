package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.entry
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.result.map
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/** The spellings a link and `exclude` have for one folder where names differing in case are one. */
class WalkOtherSpellingTest {
    private val dir = newTempDir()
    private val root = dir / "root"
    private val links = TestLinks()

    @AfterTest
    fun cleanUp() {
        links.removeAll()
        dir.deleteTree()
    }

    @Test
    fun `by path a lookup that fails never leaves out unsaid a folder that a link spells in another case`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        createDirectoriesRaw(root / "in")
        createDirectoriesRaw(dir / "Ähre")
        (dir / "Ähre" / "g").writeRaw("open")
        links.make(root / "toOther", dir / "äHRE")
        val system = FoldedByPath(dir, tellsListedNames = false)
        val walked = { failing: Failing ->
            root.walkTopDownWith(failing, Symlinks.Anywhere, setOf(root / "in")).map { it.toList() }
        }
        val whole = Failing(system, failing = -1, again = false, SystemCause.Other)
        val inOther = Path("toOther", "g")
        assertTrue(inOther in entered(walked(whole).assertSuccess()), "with no failure")

        val unsaid = (0..<whole.made).mapNotNull { failing ->
            val lookups = Failing(system, failing, again = false, SystemCause.Other)
            val steps = walked(lookups).getOrNull() ?: return@mapNotNull null
            lookups.failed.takeIf { inOther !in entered(steps) && steps.none { it is Result.Error } }
        }

        assertEquals(emptyList(), unsaid)
    }

    @Test
    fun `a folder above the root that may not be listed lets in nothing excluded by another spelling of the way`() =
        assertUnlistableWayHidesNothingExcluded(dir, FoldedByPath(dir, tellsListedNames = false))

    @Test
    fun `folders made at one time are told apart in one that may not be listed`() {
        val folded = FoldedByPath(dir, tellsListedNames = false)
        val atOneTime = object : WalkLookups by folded {
            override fun ownInfo(path: Path) = folded.ownInfo(path).map { info ->
                if (info.type != FileType.Directory) info else info.copy(size = 0, modifiedAt = MADE, changedAt = MADE)
            }
        }
        assertUnlistableWayHidesNothingExcluded(dir, atOneTime)
        if (SystemLookups.keyOrNull(dir) == null) return println("skipped: files have no key here")

        // For all kern knows a system takes these two for one name, and numbers the folder anew by each.
        val above = dir / "above"
        val other = (above / "WUERZEL").also(::createDirectoriesRaw)
        val lookups = Unlistable(atOneTime, setOf(above, above.realPath().assertSuccess()))
        val failed = (above / "Würzel").walkTopDownWith(lookups, exclude = setOf(other))
        assertEquals(other, failed.assertError<FileError.Inaccessible>().path)
    }

    @Test
    fun `no link lets in what is excluded by another spelling of a folder in one that may not be listed`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        if (SystemLookups.keyOrNull(dir) == null) return println("skipped: files have no key here")
        assertUnlistableWayLetsNoLinkIn(dir, FoldedByPath(dir, tellsListedNames = false))
    }

    @Test
    fun `a lookup that fails lets in nothing excluded below a folder that two excluded paths spell differently`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        if (SystemLookups.keyOrNull(dir) == null) return println("skipped: files have no key here")
        val above = dir / "p"
        for (folder in listOf("Root", "Beside/in", "Beside/more")) createDirectoriesRaw(above / Path(folder))
        for (folder in listOf("in", "more")) (above / "Beside" / folder / "Cafe").writeRaw("secret")
        links.make(above / "Root" / "in", above / "bESIDE" / "in" / "cafe")
        links.make(above / "Root" / "more", above / "bESIDE" / "more" / "cafe")
        val excluded = setOf(above / "BESIDE" / "in" / "CAFE", above / "beside" / "MORE" / "CAFE")
        val refused = setOf(above, above.realPath().assertSuccess())
        val system = Unlistable(FoldedByPath(dir, tellsListedNames = false), refused)
        val walked = { failing: Failing ->
            (above / "Root").walkTopDownWith(failing, Symlinks.Anywhere, excluded).map { entered(it.toList()) }
        }
        val whole = Failing(system, failing = -1, again = false, SystemCause.TooManyOpenFiles)
        assertEquals(Ok(emptySet()), walked(whole), "with no failure")

        val leaks = (0..<whole.made).mapNotNull { failing ->
            val lookups = Failing(system, failing, again = false, SystemCause.TooManyOpenFiles)
            val entered = walked(lookups).getOrNull().orEmpty()
            lookups.failed.takeIf { entered.isNotEmpty() }
        }

        assertEquals(emptyList(), leaks)
    }

    @Test
    fun `an excluded path whose spelling nothing tells fails the walk`() =
        assertUntoldSpellingFails(dir, FoldedByPath(dir, tellsListedNames = false))

    @Test
    fun `an excluded folder that the one it is in does not list is no failure`() {
        createDirectoriesRaw(root / ".snapshot" / "f")
        (root / "open").writeRaw("open")
        // As a file system hides the folder of its snapshots.
        val hidden = OsString(".snapshot")
        val byPath = object : ByPath() {
            override fun list(path: Path) = SystemLookups.list(path)
                .map { entries -> entries.filter { it.nameOrEmpty() != hidden } }
        }
        val held = object : WalkLookups by SystemLookups {
            override fun openFolder(
                path: Path,
                followLast: Boolean,
                toList: Boolean,
            ): OpenFolder? = SystemLookups.openFolder(path, followLast, toList)?.let { folder ->
                object : OpenFolder by folder {
                    override fun list(): List<OsString> = folder.list().filter { it != hidden }
                }
            }
        }

        val systems = listOfNotNull(byPath, held.takeIf { foldersHeldOpen })
        for (system in systems) for (excluded in listOf(root / ".snapshot", root / ".snapshot" / "f")) {
            val steps = root.walkTopDownWith(system, exclude = setOf(excluded)).assertSuccess().toList()
            assertEquals(setOf(Path("open")), entered(steps))
        }
    }

    @Test
    fun `an excluded name that its folder does not list and that may not be looked up fails the walk`() {
        val hidden = root / ".snapshot"
        createDirectoriesRaw(hidden)
        val folded = FoldedByPath(dir, tellsListedNames = false)
        val denying = object : WalkLookups by folded {
            private fun isHidden(path: Path) = "${path.nameOrEmpty()}".equals(".snapshot", ignoreCase = true)

            private fun denied(path: Path) = Err(FileError.Inaccessible(path, SystemCause.Denied, null))

            override fun ownInfo(path: Path) = if (isHidden(path)) denied(path) else folded.ownInfo(path)

            override fun ownKey(path: Path) = if (isHidden(path)) denied(path) else folded.ownKey(path)

            override fun list(path: Path) = folded.list(path).map { entries -> entries.filterNot(::isHidden) }
        }

        val failed = root.walkTopDownWith(denying, exclude = setOf(hidden)).assertError<FileError.Inaccessible>()
        assertEquals(hidden, failed.path)
        assertEquals(SystemCause.Denied, failed.cause)
    }

    @Test
    fun `a folder held open that the system names otherwise once it is excluded is left out`() {
        if (!foldersHeldOpen || !anyLinkTargetHere) return println(NO_FOLDER_HELD)
        val above = dir / "above"
        createDirectoriesRaw(above / "Sub" / "in")
        (above / "Sub" / "in" / "f").writeRaw("secret")
        createDirectoriesRaw(root)
        links.make(root / "toFile", Path("..", "above", "Sub", "in", "f"))
        links.make(root / "toFolder", Path("..", "above", "Sub", "in"))
        val real = above.realPath().assertSuccess()
        var isExcluding = true
        // As Linux names a folder by the spelling it was last looked up in, once it forgot the one before.
        val system = HookedFolders(system = IgnoringCase(SystemLookups, tellsListedNames = false), place = { place ->
            val excluded = place?.takeIf { isExcluding && it.startsWith(real / "Sub") }
            val names = excluded?.steps()?.drop(real.steps().size + 1)
            names?.fold(real / "SUB") { path, name -> path.entry(name) } ?: place
        })

        val walk = root.walkTopDownWith(system, Symlinks.Anywhere, setOf(above / "Sub" / "IN")).assertSuccess()
        isExcluding = false

        assertEquals(emptySet(), entered(walk.toList()))
    }
}

/** When each folder was made, as where all are within one tick of the clock. */
private val MADE = Instant.fromEpochSeconds(1)
