package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import kotlin.test.assertEquals

/** Asserts that a walk of a tree made in [dir], where names differing in case are one, tells one folder by any case. */
internal fun assertCaseTellsNoFoldersApart(dir: Path) {
    val root = dir / "root"
    createDirectoriesRaw(root / "Photos")
    (root / "Photos" / "p").writeRaw("p")
    // Used by its own case first, since Linux names an open folder by the case it was first looked up in.
    val _ = (root / "Photos").list().assertSuccess()
    val links = TestLinks()
    links.make(root / "zlink", Path("photos"))
    try {
        val walked = root.walkTopDown(Symlinks.Inside).assertSuccess().map { it.assertSuccess() }.toList()
        val seen = WalkSkip.AlreadyEntered(Path("Photos"))
        assertEquals(WalkEntry.Skipped(root / "zlink", Path("zlink"), seen), walked.last())

        val exclude = setOf(root / "Photos")
        val left = root.walkTopDown(Symlinks.Inside, exclude).assertSuccess().map { it.assertSuccess() }.toList()
        val both = listOf("Photos", "zlink").map { WalkEntry.Skipped(root / it, Path(it), WalkSkip.Excluded) }
        assertEquals<List<WalkEntry>>(both, left)
    } finally {
        links.removeAll()
    }
}
