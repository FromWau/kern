package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.entry
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.result.map
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The lookup of a real path, however it is asked for: where one fails, so does the other. */
private const val REAL_PATH = "realPath"

/** What a walk leaves out where names differing in case are one, whichever one of its lookups fails. */
class WalkFailingLookupTest {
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
     * That no walk of [root] without [excluded] on [system] enters them, whichever lookup fails for [cause], once or
     * each time.
     */
    private fun assertNeverEntered(
        system: WalkLookups,
        excluded: Set<Path>,
        cause: SystemCause,
    ) {
        for (again in listOf(false, true)) assertNeverEntered(system, excluded, cause, again)
    }

    private fun assertNeverEntered(
        system: WalkLookups,
        excluded: Set<Path>,
        cause: SystemCause,
        again: Boolean,
    ) {
        val whole = Failing(system, failing = -1, again, cause)
        val steps = root.walkTopDownWith(whole, exclude = excluded).assertSuccess().toList()
        assertEquals(open, entered(steps), "with no failure")
        var refusals = 0
        val leaks = mutableSetOf<String?>()
        val untold = mutableSetOf<String?>()
        for (failing in 0..<whole.made) {
            val lookups = Failing(system, failing, again, cause)
            val walk = root.walkTopDownWith(lookups, exclude = excluded)
            // A folder that may never be listed is walked by rules of its own.
            if (cause == SystemCause.Denied && !lookups.failed.orEmpty().startsWith(REAL_PATH)) continue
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
        assertEquals(emptySet(), leaks, "lookups whose failure let in what is excluded, again: $again")
        assertEquals(emptySet(), untold, "lookups whose failure left out what is not excluded unsaid, again: $again")
        assertTrue(refusals > 0, "no failure named what is excluded")
    }

    /** The files and folders among [steps] that are not passed over. */
    private fun entered(steps: List<Result<WalkEntry, WalkFailure>>): Set<Path> =
        steps.mapNotNull { it.getOrNull() }
            .filter { it is WalkEntry.File || it is WalkEntry.Folder }
            .map { it.relative }
            .toSet()

    private fun assertNeverEnteredByPath(cause: SystemCause) {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        for (tellsListedNames in listOf(false, true)) {
            val system = FoldedByPath(dir, tellsListedNames)
            assertNeverEntered(system, setOf(root / "in" / "CAFÉ", root / "IN" / "Übung"), cause)
        }
    }

    @Test
    fun `by path a lookup that fails never lets in what is excluded`() =
        assertNeverEnteredByPath(SystemCause.TooManyOpenFiles)

    @Test
    fun `by path a lookup that fails for no known cause never lets in what is excluded`() =
        assertNeverEnteredByPath(SystemCause.Other)

    @Test
    fun `by path a lookup that is not allowed never lets in what is excluded`() =
        assertNeverEnteredByPath(SystemCause.Denied)

    @Test
    fun `by path a lookup that fails never leaves out unsaid a folder that a link spells in another case`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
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
    fun `held open a lookup that fails never lets in what is excluded`() {
        if (!foldersHeldOpen || !anyLinkTargetHere) return println(NO_FOLDER_HELD)
        for (tellsListedNames in listOf(false, true)) {
            val system = IgnoringCase(SystemLookups, tellsListedNames)
            val excluded = setOf(root / "in" / "CAFÉ", root / "in" / "ÜBUNG")
            assertNeverEntered(system, excluded, SystemCause.TooManyOpenFiles)
        }
    }
}

/**
 * [system], but its lookup number [failing], counted from 0, fails for [cause], and with [again] each later one that
 * asks the same.
 */
private class Failing(
    private val system: WalkLookups,
    private val failing: Int,
    private val again: Boolean,
    private val cause: SystemCause,
) : WalkLookups by system {
    /** How many lookups were made. */
    var made = 0
        private set

    /** The lookup that was refused. */
    var failed: String? = null
        private set

    private val held = HookedFolders(before = { call, path -> count("$call", path) }, system = system)

    private fun count(
        call: String,
        path: Path,
    ) {
        val lookup = "$call $path"
        if (made++ != failing && !(again && lookup == failed)) return
        failed = lookup
        throw OsCallFailure(cause, path, "failed")
    }

    private fun <T> look(
        call: String,
        path: Path,
        answer: () -> Result<T, FileError.LookupError>,
    ): Result<T, FileError.LookupError> = try {
        count(call, path)
        answer()
    } catch (e: OsCallFailure) {
        Err(inaccessible(path, e))
    }

    override fun openFolder(
        path: Path,
        followLast: Boolean,
        toList: Boolean,
    ): OpenFolder? = held.openFolder(path, followLast, toList)

    override fun isLink(path: Path) = look("isLink", path) { system.isLink(path) }

    override fun info(path: Path) = look("info", path) { system.info(path) }

    override fun ownInfo(path: Path) = look("ownInfo", path) { system.ownInfo(path) }

    override fun ownKey(path: Path) = look("ownKey", path) { system.ownKey(path) }

    override fun realPath(path: Path) = look(REAL_PATH, path) { system.realPath(path) }

    override fun realOrNull(path: Path): Path? =
        look(REAL_PATH, path) { Ok(system.realOrNull(path)) }.getOrElse { null }

    override fun resolvedFrom(
        folder: RealFolder,
        link: Path,
    ): Resolved? = look("resolvedFrom", link) { Ok(system.resolvedFrom(folder, link)) }.getOrElse { null }

    override fun list(path: Path): Result<List<Path>, FileError> =
        look("list", path) { Ok(system.list(path)) }.getOrElse { return Err(it) }

    override fun openFile(
        path: Path,
        followLinks: Boolean,
    ): FileSource {
        count("openFile", path)
        return system.openFile(path, followLinks)
    }
}

/**
 * The file system's lookups by path, with a name below [top] taken in any case. A real path has each name as it is
 * listed with [tellsListedNames], as on Windows and macOS, or else as it was asked for, as on Linux and under WASI.
 */
internal class FoldedByPath(
    private val top: Path,
    override val tellsListedNames: Boolean,
) : ByPath() {
    private val realTop = top.realPath().assertSuccess()
    private val listedAt = mutableMapOf<Path, Path>()

    /** The names of [path] below [top], or null where it is not there. */
    private fun below(path: Path): List<OsString>? = listOf(top, realTop).firstOrNull { path.startsWith(it) }
        ?.let { path.steps().drop(it.steps().size) }

    /** [path] with each name as it is listed, or as it is where none is, and each link on the way there followed. */
    private fun listed(path: Path): Path = listedAt.getOrPut(path) {
        below(path)?.fold(realTop) { folder, name ->
            val there = listedEnd(folder)
            val names = SystemLookups.list(there).getOrNull().orEmpty().map { it.nameOrEmpty() }
            there.entry(names.firstOrNull { it.toString().equals(name.toString(), ignoreCase = true) } ?: name)
        } ?: path
    }

    /** Where the link at [path] leads as it spells it, or [path] itself for no link. */
    private fun followed(path: Path): Path {
        val at = listed(path)
        if (SystemLookups.isLink(at) != Ok(true)) return path
        val target = SystemLookups.linkTarget(at)
        return if (target.isAbsolute) target else at.folderOrDot() / target
    }

    /** What [path] leads to with each name as it is listed. */
    private fun listedEnd(path: Path): Path = listed(followed(path))

    override fun isLink(path: Path) = SystemLookups.isLink(listed(path))

    override fun info(path: Path) = SystemLookups.info(listedEnd(path))

    override fun ownInfo(path: Path) = SystemLookups.ownInfo(listed(path))

    override fun ownKey(path: Path) = SystemLookups.ownKey(listed(path))

    override fun linkTarget(path: Path): Path = SystemLookups.linkTarget(listed(path))

    override fun realPath(path: Path): Result<Path, FileError.LookupError> {
        val led = followed(path)
        return SystemLookups.realPath(listed(led)).map { real ->
            if (tellsListedNames) real else below(led)?.fold(realTop) { at, name -> at.entry(name) } ?: real
        }
    }

    override fun realOrNull(path: Path): Path? = realPath(path).getOrNull()

    // Spelled as the link spells it, whatever a real path tells.
    override fun resolvedFrom(
        folder: RealFolder,
        link: Path,
    ): Resolved? {
        val led = followed(link)
        return info(led).getOrNull()?.let { Resolved(led, it) }
    }

    override fun list(path: Path): Result<List<Path>, FileError> =
        SystemLookups.list(listedEnd(path)).map { entries -> entries.map { path.entry(it.nameOrEmpty()) } }

    override fun openFile(
        path: Path,
        followLinks: Boolean,
    ): FileSource = SystemLookups.openFile(listed(if (followLinks) followed(path) else path), followLinks)
}
