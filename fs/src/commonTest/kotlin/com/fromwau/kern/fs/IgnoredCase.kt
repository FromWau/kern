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
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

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
    links.make(dir / "listed" / "a", Path("photos/ONE"))
    for (name in listOf("b", "c")) links.make(dir / "listed" / name, Path("photos/tWO"))
    var lists = 0
    val lookups = object : ByPath() {
        override fun list(path: Path) = SystemLookups.list(path).also { if (path == folder) lists++ }
    }
    try {
        val files = (dir / "listed").walkTopDownWith(lookups, Symlinks.Inside, exclude = setOf(folder / "TWO"))
            .assertSuccess().mapNotNull { it.assertSuccess() as? WalkEntry.File }.map { it.relative }.toList()

        assertEquals(listOf(Path("a"), Path("Photos/one")), files)
        assertEquals(if (lookups.tellsListedNames) 1 else 3, lists, "for the excluded file, the links and the walk")
    } finally {
        links.removeAll()
    }
}

/**
 * Asserts that what is excluded by another spelling of the root is left out in [dir], where [system] takes a name in
 * any case, though the folder the root is in may not be listed, or that it fails the walk where files have no key.
 */
internal fun assertUnlistableWayHidesNothingExcluded(
    dir: Path,
    system: WalkLookups = ByPath(),
) {
    val above = dir / "above"
    for ((val name = first, val other = second) in listOf("root" to "ROOT", "Würzel" to "WÜRZEL")) {
        val root = above / name
        createDirectoriesRaw(root / "in")
        createDirectoriesRaw(above / "Übung")
        for (file in listOf("Café", "Secret", "open")) (root / "in" / file).writeRaw(file)
        val refused = above.realPath().assertSuccess()
        val keyed = Unlistable(system, setOf(above, refused), keyed = true)
        val keyless = Unlistable(system, setOf(above, refused), keyed = false)

        fun seen(
            lookups: WalkLookups,
            vararg excluded: Path,
        ) = root.walkTopDownWith(lookups, exclude = excluded.toSet()).map { steps ->
            steps.mapNotNull { it.assertSuccess() as? WalkEntry.File }.map { "${it.path.nameOrEmpty()}" }.toSet()
        }

        val all = Ok(setOf("Café", "Secret", "open"))
        val hidden = arrayOf(above / other / "in" / "Café", above / other / "in" / "SECRET")
        if (system.keyOrNull(root) != null) {
            assertEquals(Ok(setOf("open")), seen(keyed, *hidden), "$root")
            assertEquals(Ok(emptySet()), seen(keyed, above / other / "in"), "$root")
            // What is no spelling of the way to the root is no reason to fail.
            assertEquals(all, seen(keyed, above / "ÜBUNG", above / "none", above / other / "none"), "$root")
        }
        val failed = seen(keyless, *hidden).assertError<FileError.Inaccessible>()
        assertEquals(hidden.first(), failed.path)
        assertEquals(Ok(setOf("Secret", "open")), seen(keyless, root / "in" / "Café"), "$root")
        assertEquals(all, seen(keyless, above / "none", root / "in" / "none"), "$root")
    }
}

/**
 * Asserts that no link lets in what is excluded in [dir], where [system] takes a name in any case, by whatever spelling
 * either has for a folder on the way that is in one that may not be listed: the root itself, or one beside it.
 */
internal fun assertUnlistableWayLetsNoLinkIn(
    dir: Path,
    system: WalkLookups = ByPath(),
) {
    val above = dir / "p"
    val root = above / "Root"
    val links = TestLinks()
    for (folder in listOf(root / "in", above / "Beside" / "in", above / "Beside" / "more")) {
        createDirectoriesRaw(folder)
        for (file in listOf("Cafe", "Open")) (folder / file).writeRaw(file)
    }
    links.make(root / "abs", above / "ROOT" / "in" / "cafe")
    links.make(root / "rel", Path("..", "ROOT", "in", "cafe"))
    links.make(root / "absin", above / "ROOT" / "in")
    links.make(root / "beside", above / "bESIDE" / "in" / "cafe")
    links.make(root / "besideMore", above / "bESIDE" / "more" / "cafe")
    links.make(root / "besideIn", above / "bESIDE" / "in")
    val lookups = Unlistable(system, setOf(above, above.realPath().assertSuccess()), keyed = true)
    val beside = setOf(above / "BESIDE" / "in" / "CAFE", above / "beside" / "MORE" / "CAFE")
    val excludes = listOf(
        setOf(above / "ROOT" / "in" / "CAFE"),
        setOf(above / "ROOT" / "IN" / "CAFE"),
        setOf(above / "ROOT" / "IN"),
        setOf(root / "in" / "Cafe"),
    )
    try {
        for (symlinks in listOf(Symlinks.Inside, Symlinks.Anywhere)) for (exclude in excludes) {
            val seen = root.walkTopDownWith(lookups, symlinks, exclude + beside).assertSuccess().toList()

            val entered = seen.mapNotNull { it.getOrNull() }.filter { it is WalkEntry.File || it is WalkEntry.Folder }
            val names = entered.map { it.relative }.toSet()
            val left = setOf("abs", "rel", "beside", "besideMore").map { Path(it) } + Path("in", "Cafe") +
                Path("absin", "Cafe") + Path("besideIn", "Cafe")
            assertEquals(emptySet(), names intersect left.toSet(), "$symlinks without $exclude")
            assertEquals(emptyList(), seen.filterIsInstance<Result.Error<WalkFailure>>(), "$symlinks without $exclude")
            if (symlinks == Symlinks.Anywhere) assertTrue(Path("besideIn", "Open") in names, "$names")
        }
    } finally {
        links.removeAll()
    }
}

/**
 * Asserts that where files have no key in [dir], where [system] takes a name in any case, a path to leave out fails the
 * walk if it spells a name on its way as no listing tells, and never leaves nothing out unsaid.
 */
internal fun assertUntoldSpellingFails(
    dir: Path,
    system: WalkLookups = ByPath(),
) {
    val above = dir / "untold"
    val root = above / "Würzel"
    for (folder in listOf(root / "in", above / "Übung", above / "öä")) createDirectoriesRaw(folder)
    for (file in listOf("Café", "open")) (root / "in" / file).writeRaw(file)
    for (folder in listOf("Übung", "öä")) (above / folder / "f").writeRaw("f")
    val lookups = Unlistable(system, emptySet(), keyed = false)

    fun walked(excluded: Path) = root.walkTopDownWith(lookups, exclude = setOf(excluded)).map { steps ->
        steps.mapNotNull { it.assertSuccess() as? WalkEntry.File }.map { "${it.path.nameOrEmpty()}" }.toSet()
    }

    val decomposed = (root / "in" / "Cafe\u0301").takeIf { system.ownInfo(it) is Result.Success }
    // Without a letter in ASCII nothing shows that its folder ignores case.
    for (excluded in listOfNotNull(above / "ÖÄ" / "f", decomposed)) {
        assertEquals(excluded, walked(excluded).assertError<FileError.Inaccessible>().path)
    }
    for (excluded in listOf(root / "in" / "Café", root / "in" / "CAFÉ", above / "WÜRZEL" / "in" / "Café")) {
        assertEquals(Ok(setOf("open")), walked(excluded), "$excluded")
    }
    for (excluded in listOf(above / "WÜRZEL" / "none", root / "in" / "NÖNE", above / "ÜBUNG" / "f")) {
        assertEquals(Ok(setOf("Café", "open")), walked(excluded), "$excluded")
    }
}

/** [system] where the folder at each of [refused] may not be listed, and where files have a key only if [keyed]. */
internal class Unlistable(
    private val system: WalkLookups,
    private val refused: Set<Path>,
    private val keyed: Boolean,
) : WalkLookups by system {
    override fun ownKey(path: Path): Result<FileKey?, FileError.LookupError> =
        if (keyed) system.ownKey(path) else Ok(null)

    override fun list(path: Path): Result<List<Path>, FileError> =
        if (path in refused) Err(FileError.Inaccessible(path, SystemCause.Denied, null)) else system.list(path)
}

/** Names one folder lists, each with others that a file system folding case as Unicode does takes for the same. */
private val FOLDED_NAMES = listOf(
    "Kapı.txt" to listOf("kapı.TXT", "KAPı.txt"),
    "İzin.txt" to listOf("İZIN.txt"),
    "Cafe\u0301" to listOf("Caf\u00e9", "CAF\u00c9", "CAFE\u0301"),
    "Straße" to listOf("STRASSE", "strasse", "STRAßE"),
    "\ufb01le" to listOf("FILE", "file"),
    "\ud801\udc00x" to listOf("\ud801\udc28X"),
    "Über" to listOf("über", "U\u0308BER"),
)

/** The file system's lookups by path, but none that tells a file by its key, which is [key] for each. */
private class ByPathWithoutKeys(private val key: FileKey? = null) : ByPath() {
    override fun ownKey(path: Path) = Ok(key)
}

/** The keys of a file system that numbers what is there anew by each spelling, as sshfs does. */
private class KeysBySpelling {
    private val numbers = mutableMapOf<Path, Long>()

    fun of(path: Path): FileKey = FileKey(device = 1, inode = numbers.getOrPut(path) { numbers.size + 1L })
}

private class ByPathKeyedBySpelling : ByPath() {
    private val keys = KeysBySpelling()

    override fun ownKey(path: Path) = SystemLookups.ownKey(path).map { key -> key?.let { keys.of(path) } }
}

/** The held folders of such a file system, each at the spelling it was opened by. */
private class HeldKeyedBySpelling : WalkLookups by SystemLookups {
    private val keys = KeysBySpelling()

    override fun ownKey(path: Path) = SystemLookups.ownKey(path).map { key -> key?.let { keys.of(path) } }

    override fun openFolder(
        path: Path,
        followLast: Boolean,
        toList: Boolean,
    ): OpenFolder? = SystemLookups.openFolder(path, followLast, toList)?.let { Held(it, path) }

    private inner class Held(
        private val folder: OpenFolder,
        private val at: Path,
    ) : OpenFolder by folder {
        override fun status(): EntryStatus = EntryStatus(folder.status().info, keys.of(at))

        override fun statusOf(name: OsString): EntryStatus =
            EntryStatus(folder.statusOf(name).info, keys.of(at.entry(name)))

        override fun open(
            path: Path,
            followLast: Boolean,
            toList: Boolean,
        ): OpenFolder = Held(folder.open(path, followLast, toList), if (path.isAbsolute) path else at / path)

        override fun placeOrNull(): Path = at
    }
}

/**
 * Asserts that no link reads or enters what is excluded by another spelling in a tree made in [dir], where names
 * differing in case are one but have a file key each, and that ordinary names are read.
 */
internal fun assertKeysBySpellingHideNothingExcluded(dir: Path) {
    val names = FOLDED_NAMES + ("Secret" to listOf("secret", "SECRET"))
    for (isFolder in listOf(false, true)) for ((val number = index, val named = value) in names.withIndex()) {
        val root = dir.realPath().assertSuccess() / "keyed$isFolder" / "$number"
        val place = root / "in" / named.first
        createDirectoriesRaw(if (isFolder) place else root / "in")
        (if (isFolder) place / "f" else place).writeRaw("secret")
        (root / "in" / "Ünlü").writeRaw("open")
        (root / "in" / "plain").writeRaw("open")
        val links = TestLinks()
        for ((val at = index, val spelled = value) in named.second.withIndex()) {
            if (!(root / "in" / spelled).exists()) continue
            links.make(root / "to$at", Path("in") / spelled)
            if (isFolder) links.make(root / "to${at}f", Path("in") / spelled / "f")
        }
        for (name in listOf("Ünlü", "plain")) links.make(root / "open $name", Path("in") / name)
        try {
            for (lookups in listOfNotNull(ByPathKeyedBySpelling(), HeldKeyedBySpelling().takeIf { foldersHeldOpen })) {
                val steps = root.walkTopDownWith(lookups, Symlinks.Inside, setOf(place)).assertSuccess().toList()
                val seen = steps.mapNotNull { (it as? Result.Success)?.value }.filter { it !is WalkEntry.Skipped }
                val expected = setOf("in", "in/plain", "in/Ünlü", "open plain", "open Ünlü")
                assertEquals(expected, seen.map { "${it.relative}" }.toSet(), "$place by ${lookups::class.simpleName}")
            }
        } finally {
            links.removeAll()
        }
    }
}

/**
 * Asserts that a file and a folder of a tree made in [dir], where names differing in case are one, are left out by
 * every other spelling a link or `exclude` has for them. With [all] the file system folds every one of [FOLDED_NAMES].
 */
internal fun assertNoSpellingHidesWhatIsExcluded(
    dir: Path,
    all: Boolean = false,
) {
    for (isFolder in listOf(false, true)) for ((val listed = first, val spellings = second) in FOLDED_NAMES) {
        val root = dir / "spelled$isFolder" / "${FOLDED_NAMES.indexOfFirst { it.first == listed }}"
        val place = root / "in" / listed
        createDirectoriesRaw(if (isFolder) place else root / "in")
        (if (isFolder) place / "f" else place).writeRaw("secret")
        (root / "in" / "Ünlü").writeRaw("open")
        // Used as listed first, since Linux names an open folder by the case it was first looked up in.
        if (isFolder) place.list().assertSuccess()
        for (spelled in spellings) {
            val isOne = (root / "in" / spelled).exists()
            if (all) assertTrue(isOne, "$spelled is $listed here")
            if (!isOne) continue
            val links = TestLinks()
            links.make(root / "to", Path("in") / spelled)
            links.make(root / "toOpen", Path("in/Ünlü"))
            try {
                assertLeftOut(root, place, spelled)
            } finally {
                links.removeAll()
            }
        }
    }
}

/** Asserts that the links `to`, which spells [place] as [spelled], and `toOpen` below [root] are told apart. */
private fun assertLeftOut(
    root: Path,
    place: Path,
    spelled: String,
) {
    val isFolder = place.fileType().assertSuccess() == FileType.Directory
    val to = Path("to")
    for (lookups in listOf(SystemLookups, ByPath(), ByPathWithoutKeys(), ByPathWithoutKeys(FileKey(1, 0)))) {
        val what = "$place as $spelled by ${lookups::class.simpleName}"
        val hasKeys = lookups !is ByPathWithoutKeys || lookups.tellsListedNames
        val excluding = if (hasKeys) listOf(place, root / "in" / spelled) else listOf(place)
        for (exclude in excluding) {
            val steps = root.walkTopDownWith(lookups, Symlinks.Inside, setOf(exclude)).assertSuccess().toList()
            val walked = steps.mapNotNull { (it as? Result.Success)?.value }
            val failed = steps.mapNotNull { (it as? Result.Error)?.error?.relative }

            // Without a key a name that only ASCII letters tell apart is still sure, and any other fails.
            val isLeft = walked.any { it.relative == to && (it as? WalkEntry.Skipped)?.why == WalkSkip.Excluded }
            assertEquals(if (isLeft) emptyList() else listOf(to), failed, what)
            assertTrue(walked.none { it !is WalkEntry.Skipped && it.relative.startsWith(to) }, what)
            val left = walked.filterIsInstance<WalkEntry.Skipped>().associate { it.relative to it.why }
            assertEquals(WalkSkip.Excluded, left[Path("in") / place.nameOrEmpty()], what)
            if (hasKeys) assertTrue(isLeft, what)
            assertIs<WalkEntry.File>(walked.firstOrNull { it.relative == Path("toOpen") }, what)
        }
        if (!hasKeys) continue
        val walked = root.walkTopDownWith(lookups, Symlinks.Inside).assertSuccess().map { it.assertSuccess() }
        val seen = walked.first { it.relative == to }
        if (isFolder) {
            val why = WalkSkip.AlreadyEntered(Path("in") / place.nameOrEmpty())
            assertEquals<WalkEntry>(WalkEntry.Skipped(root / "to", to, why), seen, what)
        } else {
            assertIs<WalkEntry.File>(seen, what)
        }
    }
}

/** Asserts that files whose names differ by `i` and `ı`, in a tree made in [dir], are never taken for each other. */
internal fun assertDotlessIsAnotherName(dir: Path) {
    val root = dir / "dotless"
    createDirectoriesRaw(root)
    (root / "Kapi.txt").writeRaw("dotted")
    if ((root / "KAPı.TXT").exists()) return println("skipped: i and ı are one letter here")
    (root / "KAPı.TXT").writeRaw("dotless")
    val links = TestLinks()
    links.make(root / "toDotted", Path("kapi.TXT"))
    links.make(root / "toDotless", Path("kapı.txt"))
    try {
        val dotted = setOf("Kapi.txt", "toDotted")
        val dotless = setOf("KAPı.TXT", "toDotless")
        for (lookups in listOf(SystemLookups, ByPath())) for (name in listOf("kapi.TXT", "kapı.txt")) {
            val left = if (name == "kapi.TXT") dotted else dotless
            val other = dotted + dotless - left
            val walked = root.walkTopDownWith(lookups, Symlinks.Inside, exclude = setOf(root / name)).assertSuccess()
                .map { it.assertSuccess() }.toList()
            val what = "without $name by ${lookups::class.simpleName}"
            val skipped = walked.filterIsInstance<WalkEntry.Skipped>().map { it.relative.toString() }
            assertEquals(left, skipped.toSet(), what)
            assertEquals(other, walked.filterIsInstance<WalkEntry.File>().map { it.relative.toString() }.toSet(), what)
        }
    } finally {
        links.removeAll()
    }
}

/** Asserts that a link into an unlistable folder made in [dir] fails only where it may be an excluded file. */
internal fun assertOnlyADoubtfulLinkFails(dir: Path) {
    val root = dir / "unlisted"
    val folder = root / "Files"
    createDirectoriesRaw(folder)
    for (name in listOf("Secret", "other", "Ünlü")) (folder / name).writeRaw(name)
    // `Hard` has a second hard link, which may be the one its link means.
    (folder / "Hard").writeRaw("Hard")
    val hardLinks = (root / "hard").hardLinkedTo(folder / "Hard")
    val names = listOf("secret", "OTHER", "Ünlü") + if (hardLinks) listOf("hARD") else emptyList()
    val links = TestLinks()
    for (name in names) links.make(root / "to-$name", Path("Files") / name)
    val real = folder.realPath().assertSuccess()

    fun walked(lookups: WalkLookups): List<String> =
        root.walkTopDownWith(lookups, Symlinks.Inside, setOf(folder / "Secret", folder / "Hard")).assertSuccess()
            .mapNotNull { step ->
                when (step) {
                    is Result.Success if step.value.relative.toString().startsWith("to-") ->
                        "${step.value.relative} ${(step.value as? WalkEntry.Skipped)?.why ?: "read"}"
                    is Result.Error if step.error.relative.toString().startsWith("to-") ->
                        "${step.error.relative} failed"
                    else -> null
                }
            }.toList()

    class Unlistable(private val keyOf: (Path) -> FileKey?) : ByPath() {
        override fun list(path: Path): Result<List<Path>, FileError> {
            if (path != real && path != folder) return SystemLookups.list(path)
            return Err(FileError.Inaccessible(path, SystemCause.Denied, null))
        }

        override fun ownKey(path: Path) = Ok(keyOf(path))
    }
    try {
        val excluded = "to-secret ${WalkSkip.Excluded}"
        val hard = if (hardLinks) listOf("to-hARD failed") else emptyList()
        // Any name beyond ASCII may be a spelling of the excluded file, whatever its key.
        val keyed = listOf("to-OTHER read") + hard + listOf(excluded, "to-Ünlü failed")
        assertEquals(keyed, walked(Unlistable(SystemLookups::keyOrNull)))
        val keyless = listOf("to-OTHER read") + hard + listOf("to-secret failed", "to-Ünlü failed")
        for (key in listOf(null, FileKey(1, 0))) assertEquals(keyless, walked(Unlistable { key }), "key $key")
    } finally {
        links.removeAll()
    }
}
