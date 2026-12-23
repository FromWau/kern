package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What a walk leaves out where names differing in case are one, whichever one of its lookups fails, with [again] each
 * time it is made. With [tellsListedNames] a real path has each name as it is listed.
 */
abstract class WalkFailingLookupTest(
    private val again: Boolean,
    private val tellsListedNames: Boolean,
) {
    private val dir = newTempDir()
    private val root = dir / "root"
    private val links = TestLinks()

    /** What a walk without the excluded ones enters. */
    private val open = mutableSetOf(Path("in"), Path("in", "plain"), Path("toPlain"))

    init {
        createDirectoriesRaw(root / "in" / "Übung")
        (root / "in" / "Café").writeRaw("secret")
        (root / "in" / "Übung" / "f").writeRaw("secret")
        (root / "in" / "plain").writeRaw("open")
        // Not excluded itself, but a lookup of the excluded file that fails leaves its key to this one alone.
        if ((root / "in" / "Zoë").hardLinkedTo(root / "in" / "Café")) open += Path("in", "Zoë")
        // Each in a case of its own, which only the stand-in follows where the file system tells case apart.
        links.make(root / "toFile", Path("in", "cAFÉ"))
        links.make(root / "toFolder", Path("in", "üBUNG"))
        links.make(root / "toPlain", Path("in", "plain"))
    }

    @AfterTest
    fun cleanUp() {
        links.removeAll()
        dir.deleteTree()
    }

    /**
     * That no walk of [root] without [excluded] on [system] enters them, whichever lookup fails for [cause], or
     * whichever of the kind [only].
     */
    private fun assertNeverEntered(
        system: WalkLookups,
        excluded: Set<Path>,
        cause: SystemCause,
        only: String? = null,
    ) {
        val whole = Failing(system, failing = -1, again, cause, only)
        val steps = root.walkTopDownWith(whole, exclude = excluded).assertSuccess().toList()
        assertEquals(open, entered(steps), "with no failure")
        var refusals = 0
        val leaks = mutableSetOf<String?>()
        val untold = mutableSetOf<String?>()
        for (failing in 0..<whole.made) {
            val lookups = Failing(system, failing, again, cause, only)
            val walk = root.walkTopDownWith(lookups, exclude = excluded)
            if (walk is Result.Error) {
                val error = walk.error as FileError.Inaccessible
                assertEquals(cause, error.cause, "${lookups.failed}")
                assertTrue(error.path in excluded + root, "$error for ${lookups.failed}")
                if (error.path in excluded) refusals++
            } else {
                val steps = walk.assertSuccess().toList()
                val entered = entered(steps)
                if (!open.containsAll(entered)) leaks += lookups.failed
                if (!entered.containsAll(open) && steps.none { it is Result.Error }) untold += lookups.failed
            }
        }
        assertEquals(emptySet(), leaks, "lookups whose failure let in what is excluded")
        assertEquals(emptySet(), untold, "lookups whose failure left out what is not excluded unsaid")
        assertTrue(refusals > 0, "no failure named what is excluded")
    }

    private fun assertNeverEnteredByPath(
        cause: SystemCause,
        only: String? = null,
    ) {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        val excluded = setOf(root / "in" / "CAFÉ", root / "IN" / "Übung")
        assertNeverEntered(FoldedByPath(dir, tellsListedNames), excluded, cause, only)
    }

    @Test
    fun `by path a lookup that fails never lets in what is excluded`() =
        assertNeverEnteredByPath(SystemCause.TooManyOpenFiles)

    @Test
    fun `by path a lookup that fails for no known cause never lets in what is excluded`() =
        assertNeverEnteredByPath(SystemCause.Other)

    @Test
    fun `by path a real path that may not be told never lets in what is excluded`() =
        // A folder that may never be listed is walked by rules of its own.
        assertNeverEnteredByPath(SystemCause.Denied, only = REAL_PATH)

    @Test
    fun `held open a lookup that fails never lets in what is excluded`() {
        if (!foldersHeldOpen || !anyLinkTargetHere) return println(NO_FOLDER_HELD)
        val excluded = setOf(root / "in" / "CAFÉ", root / "in" / "ÜBUNG")
        assertNeverEntered(IgnoringCase(SystemLookups, tellsListedNames), excluded, SystemCause.TooManyOpenFiles)
    }
}

class WalkLookupFailingOnceTest : WalkFailingLookupTest(again = false, tellsListedNames = false)

class WalkLookupFailingEachTimeTest : WalkFailingLookupTest(again = true, tellsListedNames = false)

class WalkListedLookupFailingOnceTest : WalkFailingLookupTest(again = false, tellsListedNames = true)

class WalkListedLookupFailingEachTimeTest : WalkFailingLookupTest(again = true, tellsListedNames = true)
