package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** How often a walk lists a folder to tell which names in it are spellings of an excluded one. */
class WalkExcludedNamesTest {
    private val dir = newTempDir()
    private val big = dir / "big"
    private val links = TestLinks()
    private var lists = 0
    private var mayList = true
    private val lookups = HookedFolders(before = { call, at ->
        if (call == HeldCall.List && at.nameOrNull().toString() == "big") {
            if (!mayList) throw OsCallFailure(SystemCause.Denied, at, "listing it is refused")
            lists++
        }
    })

    init {
        createDirectoriesRaw(big)
    }

    @AfterTest
    fun cleanUp() {
        links.removeAll()
        dir.deleteTree()
    }

    /** The files a walk without [exclude] yields. */
    private fun filesWithout(
        exclude: Set<Path>,
        symlinks: Symlinks = Symlinks.Inside,
    ): Set<Path> = dir.walkTopDownWith(lookups, symlinks, exclude).assertSuccess()
        .mapNotNull { it.assertSuccess() as? WalkEntry.File }.mapTo(mutableSetOf()) { it.relative }

    @Test
    fun `a folder is listed once for all the excluded files in it`() {
        if (!foldersHeldOpen) return println(NO_FOLDER_HELD)
        val excluded = List(20) { (big / "Secret$it").writeRaw("x") }.toSet()
        (big / "open").writeRaw("x")

        for (symlinks in Symlinks.entries) {
            lists = 0
            assertEquals(setOf(Path("big/open")), filesWithout(excluded, symlinks), "$symlinks")
            assertEquals(if (heedsCase()) 1 else 2, lists, "one for the excluded files and one to walk it, $symlinks")
        }
    }

    @Test
    fun `a folder that heeds case is listed once more for all the excluded names with a tilde`() {
        if (!foldersHeldOpen) return println(NO_FOLDER_HELD)
        val excluded = List(20) { (big / "Notes$it~").writeRaw("x") }.toSet()
        (big / "open").writeRaw("x")

        assertEquals(setOf(Path("big/open")), filesWithout(excluded))
        assertEquals(2, lists, "one for the excluded files and one to walk it")
    }

    @Test
    fun `a folder is listed once for all the links to hard links of excluded files in it`() {
        if (!foldersHeldOpen) return println(NO_FOLDER_HELD)
        val excluded = List(20) { (big / "Secret$it").writeRaw("x") }
        if ((big / "secret0").exists()) return println("skipped: names differing in case are one file here")
        for ((val at = index, val file = value) in excluded.withIndex()) {
            if (!(big / "secret$at").hardLinkedTo(file)) return println("skipped: no hard links here")
            links.make(dir / "to$at", Path("big/secret$at"))
        }

        val expected = List(20) { listOf(Path("to$it"), Path("big/secret$it")) }.flatten().toSet()
        assertEquals(expected, filesWithout(excluded.toSet()))
        assertEquals(2, lists, "one for the links and one to walk it")
    }

    @Test
    fun `a link to a hard link of an excluded file with a name of its own is read`() {
        if (!foldersHeldOpen) return println(NO_FOLDER_HELD)
        val secret = (big / "Secret").writeRaw("x")
        if (!(big / "copy").hardLinkedTo(secret)) return println("skipped: no hard links here")
        links.make(dir / "to", Path("big/copy"))

        assertEquals(setOf(Path("to"), Path("big/copy")), filesWithout(setOf(secret)))
        // Only the listing tells `copy` from a short name of the excluded file, which has its inode too.
        val listed = if (heedsCase()) 2 else 3
        assertEquals(listed, lists, "one for the excluded file if case is ignored, one for the link and one to walk it")
    }

    @Test
    fun `a hard link of an excluded file with a name beyond ASCII is a file of its own`() {
        if (!foldersHeldOpen) return println(NO_FOLDER_HELD)
        val secret = (big / "Secret").writeRaw("x")
        if (!(big / "café").hardLinkedTo(secret)) return println("skipped: no hard links here")
        for (name in listOf("a", "b")) links.make(dir / name, Path("big/café"))

        assertEquals(setOf(Path("a"), Path("b"), Path("big/café")), filesWithout(setOf(secret)))
        val listed = if (heedsCase()) 2 else 3
        assertEquals(listed, lists, "one for the excluded file, one for the links and one to walk it")
    }

    /** Whether a name in another case is another name here, as a folder that cannot be listed has to show. */
    private fun heedsCase(): Boolean = !(dir / "BIG").exists()

    @Test
    fun `in a folder that may only be searched a link to a name without an ASCII letter is followed`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        if (!heedsCase()) return println("skipped: names differing in case are one file here")
        val names = listOf("日本", "é", "ÆØÅ", "123")
        for (name in names) (big / name).writeRaw(name)
        for (name in names) links.make(dir / "to $name", Path("big") / name)
        for (excluded in listOf("Geheim", "Café")) {
            val secret = (big / excluded).writeRaw("secret")
            big.withMode(0b001_001_001, stillWorks = { big.list() is Result.Success }) {
                for (system in listOf(SystemLookups, ByPath())) {
                    val files = dir.walkTopDownWith(system, exclude = setOf(secret)).assertSuccess()
                        .mapNotNull { (it as? Result.Success)?.value as? WalkEntry.File }.map { "${it.relative}" }

                    val what = "without $excluded by ${system::class.simpleName}"
                    assertEquals(names.map { "to $it" }.toSet(), files.toSet(), what)
                }
            }
        }
    }

    @Test
    fun `a mirror below a folder that may only be searched copies what links to names without an ASCII letter`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        if (!heedsCase()) return println("skipped: names differing in case are one file here")
        val home = dir / "home"
        val source = home / "ann" / "src"
        val target = home / "ann" / "backup"
        for (folder in listOf(source, target, home / "日本")) createDirectoriesRaw(folder)
        (home / "日本" / "f").writeRaw("f")
        links.make(source / "folder", Path("../../日本"))
        links.make(source / "file", Path("../../日本/f"))

        home.withMode(0b001_001_001, stillWorks = { home.list() is Result.Success }) {
            val report = target.writer().assertSuccess().use { source.mirrorTo(it, Symlinks.Anywhere).assertSuccess() }

            assertEquals(emptyList(), report.failures)
            assertEquals(listOf("f", "f"), listOf(target / "file", target / "folder" / "f").map { it.readRaw() })
        }
    }

    @Test
    fun `in a folder that may not be listed only a link that may lead to an excluded file is a failure`() {
        if (!foldersHeldOpen) return println(NO_FOLDER_HELD)
        val secret = (big / "Secret").writeRaw("x")
        // Of another size, since where case is ignored `café` is doubtful if it looks like the excluded file.
        for (name in listOf("open", "café")) (big / name).writeRaw("open")
        val other = big / "secret"
        if (heedsCase()) other.writeRaw("x")
        for (name in listOf("open", "café", "secret")) links.make(dir / "to $name", Path("big/$name"))
        mayList = false

        // Linux repeats a name as asked, macOS tells it as listed.
        val asListed = object : WalkLookups by lookups {
            override val tellsListedNames: Boolean get() = true
        }
        for (system in listOf(lookups, asListed)) {
            val walked = dir.walkTopDownWith(system, exclude = setOf(secret)).assertSuccess().toList()

            val files = walked.mapNotNull { ((it as? Result.Success)?.value as? WalkEntry.File)?.relative }
            val skipped = walked.mapNotNull { (it as? Result.Success)?.value as? WalkEntry.Skipped }
            val failed = walked.mapNotNull { (it as? Result.Error)?.error?.path }
            // One inode for `CAFÉ` and `café` is no proof where names are as asked: a client can fold case by itself.
            val doubtful = if (heedsCase() || system.tellsListedNames) emptySet() else setOf("to café")
            val left = if (heedsCase()) emptySet() else setOf("to secret")
            val what = "listed names told: ${system.tellsListedNames}"
            assertEquals(setOf("to café", "to open", "to secret") - doubtful - left, files.map { "$it" }.toSet(), what)
            val why = skipped.associate { "${it.relative}" to it.why }
            assertEquals(left.associateWith { WalkSkip.Excluded }, why, what)
            assertEquals(doubtful.map { dir / it }.toSet() + big, failed.toSet(), what)
        }
    }
}
