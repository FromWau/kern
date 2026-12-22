package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import kotlin.test.assertEquals
import kotlin.test.assertIs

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
        for (lookups in listOf(SystemLookups, ByPath())) {
            val walked = root.walkTopDownWith(lookups, Symlinks.Inside).assertSuccess().map { it.assertSuccess() }
            val seen = WalkSkip.AlreadyEntered(Path("Photos"))
            assertEquals(WalkEntry.Skipped(root / "zlink", Path("zlink"), seen), walked.last())

            for (name in listOf("Photos", "PHOTOS")) {
                val left = root.walkTopDownWith(lookups, Symlinks.Inside, exclude = setOf(root / name))
                    .assertSuccess().map { it.assertSuccess() }.toList()
                val both = listOf("Photos", "zlink").map { WalkEntry.Skipped(root / it, Path(it), WalkSkip.Excluded) }
                assertEquals<List<WalkEntry>>(both, left, "without $name")
            }
        }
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
        for (lookups in listOf(SystemLookups, UnstableNumbers(), ByPath())) {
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

/**
 * Asserts that a file of a tree made in [dir], where names differing in case are one, stays left out when its name
 * changes case and back while it is walked, with a hard link of it elsewhere or without.
 */
internal fun assertAChangeOfCaseHidesNoExcludedFile(dir: Path) {
    for (byPath in listOf(false, true)) for (hardLinked in listOf(false, true)) {
        val root = dir / "changed$hardLinked$byPath"
        val folder = root / "files"
        for (it in listOf("files", "x1", "x2")) createDirectoriesRaw(root / it)
        val secret = (folder / "Secret").writeRaw("secret")
        if (hardLinked && !(root / "other").hardLinkedTo(secret)) return println("skipped: no hard links here")
        // By another name in between, since a rename that changes only the case does nothing on Linux.
        fun rename(
            from: String,
            to: String,
        ) {
            renameOver(folder / from, folder / "between")
            renameOver(folder / "between", folder / to)
        }
        val links = TestLinks()
        links.make(root / "x1" / "a", Path("../files/secret"))
        links.make(root / "x2" / "b", Path("../files/secret"))
        if (hardLinked) links.make(root / "to", Path("OTHER"))
        try {
            val seen = mutableMapOf<Path, WalkEntry>()
            val lookups = if (byPath) ByPath() else SystemLookups
            for (step in root.walkTopDownWith(lookups, Symlinks.Inside, setOf(secret)).assertSuccess()) {
                val entry = step.assertSuccess()
                seen[entry.relative] = entry
                if (entry.relative == Path("files/Secret")) rename("Secret", "secret")
                if (entry.relative == Path("x1/a")) rename("secret", "Secret")
            }

            val last = Path("x2/b")
            assertEquals<WalkEntry?>(WalkEntry.Skipped(root / last, last, WalkSkip.Excluded), seen[last])
            val first = Path("x1/a")
            if (foldersHeldOpen && !byPath && !hardLinked) {
                assertEquals<WalkEntry?>(WalkEntry.Skipped(root / first, first, WalkSkip.Excluded), seen[first])
            }
            // Another name of the excluded file is not excluded, by whatever case a link spells it.
            if (hardLinked) assertIs<WalkEntry.File>(seen[Path("to")])
        } finally {
            links.removeAll()
        }
    }
}

/**
 * Asserts that a link of a tree made in [dir], where names differing in case are one, is not taken to lead out when it
 * spells the way to the root in another case.
 */
internal fun assertCaseLeadsNoLinkOut(dir: Path) {
    val root = dir / "Tree"
    createDirectoriesRaw(root / "sub")
    (root / "file").writeRaw("in")
    (root / "sub" / "f").writeRaw("in")
    (dir / "outside").writeRaw("out")
    // Used by its own case first, since Linux names an open folder by the case it was first looked up in.
    val _ = (root / "sub").list().assertSuccess()
    val links = TestLinks()
    links.make(root / "toFile", Path("../TREE/file"))
    links.make(root / "toFolder", Path("../TREE/sub"))
    links.make(root / "toOutside", Path("../OUTSIDE"))
    try {
        for (lookups in listOf(SystemLookups, ByPath())) for (spelled in listOf("Tree", "tree")) {
            val walked = (dir / spelled).walkTopDownWith(lookups, Symlinks.Inside).assertSuccess()
                .map { it.assertSuccess() }.associateBy { it.relative }
            assertEquals("in", assertIs<WalkEntry.File>(walked[Path("toFile")]).readText().assertSuccess(), spelled)
            val folder = WalkSkip.AlreadyEntered(Path("sub"))
            assertEquals(folder, assertIs<WalkEntry.Skipped>(walked[Path("toFolder")]).why, spelled)
            assertEquals(WalkSkip.LeadsOutside, assertIs<WalkEntry.Skipped>(walked[Path("toOutside")]).why, spelled)
        }
    } finally {
        links.removeAll()
    }
}

/** Asserts that a walk by paths of a tree made in [dir], where names differing in case are one, lists none per link. */
internal fun assertCaseListsAFolderOnceForAllLinks(dir: Path) {
    val folder = dir / "listed" / "Photos"
    createDirectoriesRaw(folder)
    for (name in listOf("one", "two")) (folder / name).writeRaw(name)
    val links = TestLinks()
    for (name in listOf("a", "b", "c")) links.make(dir / "listed" / name, Path("photos/ONE"))
    var lists = 0
    val lookups = object : ByPath() {
        override fun list(path: Path) = SystemLookups.list(path).also { if (path == folder) lists++ }
    }
    try {
        val files = (dir / "listed").walkTopDownWith(lookups, Symlinks.Inside, exclude = setOf(folder / "TWO"))
            .assertSuccess().mapNotNull { it.assertSuccess() as? WalkEntry.File }.map { it.relative }.toList()

        assertEquals(listOf(Path("a"), Path("b"), Path("c"), Path("Photos/one")), files)
        assertEquals(if (lookups.tellsListedNames) 1 else 3, lists, "for the excluded file, the links and the walk")
    } finally {
        links.removeAll()
    }
}
