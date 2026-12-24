package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

private const val CASE_TELLS_APART = "skipped: names differing in case are different files here"

/** A walk on a file system that ignores case, as macOS and Windows have by default. */
class WalkIgnoredCaseTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    /** Whether names differing in case are one file here. */
    private fun ignoresCase(): Boolean = ignoresCaseIn(dir)

    @Test
    fun `a link that spells a folder in another case leads to that folder`() {
        if (!ignoresCase()) return println(CASE_TELLS_APART)

        assertCaseTellsNoFoldersApart(dir)
    }

    @Test
    fun `a link that spells the way to the root in another case does not lead out`() {
        if (!ignoresCase()) return println(CASE_TELLS_APART)

        assertCaseLeadsNoLinkOut(dir)
    }

    @Test
    fun `a folder is listed once for all the links that spell a name in it in another case`() {
        if (!ignoresCase()) return println(CASE_TELLS_APART)

        assertCaseListsAFolderOnceForAllLinks(dir)
    }

    @Test
    fun `an excluded file is left out by every other spelling the file system takes for its name`() {
        if (!ignoresCase()) return println(CASE_TELLS_APART)

        assertNoSpellingHidesWhatIsExcluded(dir, isFolder = false)
    }

    @Test
    fun `an excluded folder is left out by every other spelling the file system takes for its name`() {
        if (!ignoresCase()) return println(CASE_TELLS_APART)

        assertNoSpellingHidesWhatIsExcluded(dir, isFolder = true)
    }

    @Test
    fun `a name with a dotless i is another than the one with a dot`() {
        if (!ignoresCase()) return println(CASE_TELLS_APART)

        assertDotlessIsAnotherName(dir)
    }

    @Test
    fun `a link into a folder that cannot be listed fails only where it may be an excluded file`() {
        if (!ignoresCase() || SystemLookups.tellsListedNames) return println(CASE_TELLS_APART)

        assertOnlyADoubtfulLinkFails(dir)
    }

    @Test
    fun `what is excluded is not read by another spelling where each spelling has a file key of its own`() {
        if (!ignoresCase() || SystemLookups.tellsListedNames) return println(CASE_TELLS_APART)

        assertKeysBySpellingHideNothingExcluded(dir)
    }

    @Test
    fun `a file excluded in one case is left out in any other`() {
        if (!ignoresCase()) return println(CASE_TELLS_APART)

        assertCaseHidesNoExcludedFile(dir)
    }

    @Test
    fun `an excluded file whose name changes case and back during the walk is left out`() {
        if (!ignoresCase()) return println(CASE_TELLS_APART)

        assertAChangeOfCaseHidesNoExcludedFile(dir)
    }

    @Test
    fun `a folder that heeds case is listed only to be walked however many links lead into it`() {
        if (ignoresCase()) return println("skipped: names differing in case are one file here")
        createDirectoriesRaw(dir / "in" / "sub")
        val links = TestLinks()
        for (name in listOf("a", "b", "c")) links.make(dir / name, Path("in/sub"))
        val listed = mutableListOf<Path>()
        val lookups = object : ByPath() {
            override fun list(path: Path) = SystemLookups.list(path).also { listed += path }
        }

        val _ = dir.walkTopDownWith(lookups, Symlinks.Inside).assertSuccess().count()

        assertEquals(listOf(dir, dir / "in", dir / "in" / "sub"), listed)
        links.removeAll()
    }

    @Test
    fun `a hard link of an excluded file with a name in another case is a file of its own`() {
        if (ignoresCase() || !anyLinkTargetHere) return println("skipped: names differing in case are one file here")
        val secret = (dir / "Secret").writeRaw("secret")
        if (!(dir / "secret").hardLinkedTo(secret)) return println("skipped: no hard links here")
        createLink(dir / "to", Path("secret"))?.let { throw it }

        val walked = dir.walkTopDown(Symlinks.Inside, exclude = setOf(secret)).assertSuccess()
            .mapNotNull { it.assertSuccess() as? WalkEntry.File }.map { it.relative }.toList()

        assertEquals(listOf(Path("secret"), Path("to")), walked)
        deleteLink(dir / "to")?.let { throw it }
    }
}
