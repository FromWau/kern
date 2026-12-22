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

/** Asserts that a file of a tree made in [dir], where names differing in case are one, is left out by any case. */
internal fun assertCaseHidesNoExcludedFile(dir: Path) {
    val root = dir / "files"
    createDirectoriesRaw(root)
    (root / "Secret.txt").writeRaw("secret")
    (root / "open.txt").writeRaw("open")
    val links = TestLinks()
    links.make(root / "to", Path("secret.txt"))
    links.make(root / "toOpen", Path("OPEN.txt"))
    try {
        for (lookups in listOf(SystemLookups, UnstableNumbers())) {
            for (name in listOf("Secret.txt", "SECRET.txt")) {
                val walked = root.walkTopDownWith(lookups, Symlinks.Inside, exclude = setOf(root / name))
                    .assertSuccess().map { it.assertSuccess() }.toList()

                val left = listOf("Secret.txt", "to").map { WalkEntry.Skipped(root / it, Path(it), WalkSkip.Excluded) }
                assertEquals<List<WalkEntry>>(left, walked.filterIsInstance<WalkEntry.Skipped>(), "without $name")
                val files = walked.filterIsInstance<WalkEntry.File>().map { it.relative }
                assertEquals(listOf(Path("open.txt"), Path("toOpen")), files, "without $name")
            }
        }
        val asLinks = root.walkTopDown(Symlinks.AsLinks, exclude = setOf(root / "TO")).assertSuccess()
            .map { it.assertSuccess() }.filterIsInstance<WalkEntry.Skipped>().toList()
        assertEquals(listOf(WalkEntry.Skipped(root / "to", Path("to"), WalkSkip.Excluded)), asLinks)
    } finally {
        links.removeAll()
    }
}
