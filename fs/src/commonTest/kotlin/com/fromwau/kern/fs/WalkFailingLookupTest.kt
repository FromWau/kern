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

    /** That no walk of [root] without [excluded] on [system] reads them, whichever lookup fails, once or each time. */
    private fun assertNeverRead(
        system: WalkLookups,
        excluded: Set<Path>,
    ) {
        for (again in listOf(false, true)) assertNeverRead(system, excluded, again)
    }

    private fun assertNeverRead(
        system: WalkLookups,
        excluded: Set<Path>,
        again: Boolean,
    ) {
        val whole = Failing(system, failing = -1, again)
        assertEquals(open, entered(root.walkTopDownWith(whole, exclude = excluded)), "with no failure")
        var refusals = 0
        val leaks = mutableSetOf<String?>()
        for (failing in 0..<whole.made) {
            val lookups = Failing(system, failing, again)
            val walk = root.walkTopDownWith(lookups, exclude = excluded)
            if (walk is Result.Error) {
                val error = walk.error as FileError.Inaccessible
                assertEquals(SystemCause.TooManyOpenFiles, error.cause, "${lookups.failed}")
                assertTrue(error.path in excluded + root, "$error for ${lookups.failed}")
                if (error.path in excluded) refusals++
            } else if (!open.containsAll(entered(walk))) {
                leaks += lookups.failed
            }
        }
        assertEquals(emptySet(), leaks, "lookups whose failure let in what is excluded, again: $again")
        assertTrue(refusals > 0, "no failure named what is excluded")
    }

    /** The files and folders [walk] yields that are not passed over. */
    private fun entered(walk: Result<Sequence<Result<WalkEntry, WalkFailure>>, FileError>): Set<Path> =
        walk.assertSuccess()
            .mapNotNull { it.getOrNull() }
            .filter { it is WalkEntry.File || it is WalkEntry.Folder }
            .map { it.relative }
            .toSet()

    @Test
    fun `by path a lookup that fails never lets in what is excluded`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        for (tellsListedNames in listOf(false, true)) {
            val system = FoldedByPath(dir, tellsListedNames)
            assertNeverRead(system, setOf(root / "in" / "CAFÉ", root / "IN" / "Übung"))
        }
    }

    @Test
    fun `held open a lookup that fails never lets in what is excluded`() {
        if (!foldersHeldOpen || !anyLinkTargetHere) return println(NO_FOLDER_HELD)
        for (tellsListedNames in listOf(false, true)) {
            val system = IgnoringCase(SystemLookups, tellsListedNames)
            assertNeverRead(system, setOf(root / "in" / "CAFÉ", root / "in" / "ÜBUNG"))
        }
    }
}

/**
 * [system], but its lookup number [failing], counted from 0, is refused as one with too many files open, and with
 * [again] each later one that asks the same.
 */
private class Failing(
    private val system: WalkLookups,
    private val failing: Int,
    private val again: Boolean,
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
        throw OsCallFailure(SystemCause.TooManyOpenFiles, path, "too many open files")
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

    override fun realPath(path: Path) = look("realPath", path) { system.realPath(path) }

    override fun realOrNull(path: Path): Path? =
        look("realOrNull", path) { Ok(system.realOrNull(path)) }.getOrElse { null }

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
private class FoldedByPath(
    private val top: Path,
    override val tellsListedNames: Boolean,
) : ByPath() {
    private val realTop = top.realPath().assertSuccess()
    private val listedAt = mutableMapOf<Path, Path>()

    /** The names of [path] below [top], or null where it is not there. */
    private fun below(path: Path): List<OsString>? = listOf(top, realTop).firstOrNull { path.startsWith(it) }
        ?.let { path.steps().drop(it.steps().size) }

    /** [path] with each name as it is listed, or as it is where none is. */
    private fun listed(path: Path): Path = listedAt.getOrPut(path) {
        below(path)?.fold(realTop) { folder, name ->
            val names = SystemLookups.list(folder).getOrNull().orEmpty().map { it.nameOrEmpty() }
            folder.entry(names.firstOrNull { it.toString().equals(name.toString(), ignoreCase = true) } ?: name)
        } ?: path
    }

    /** Where the link at [path] leads as it spells it, or [path] itself for no link. */
    private fun followed(path: Path): Path {
        val at = listed(path)
        return if (SystemLookups.isLink(at) == Ok(true)) at.folderOrDot() / SystemLookups.linkTarget(at) else path
    }

    override fun isLink(path: Path) = SystemLookups.isLink(listed(path))

    override fun info(path: Path) = SystemLookups.info(listed(followed(path)))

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
        SystemLookups.list(listed(path)).map { entries -> entries.map { path.entry(it.nameOrEmpty()) } }

    override fun openFile(
        path: Path,
        followLinks: Boolean,
    ): FileSource = SystemLookups.openFile(listed(if (followLinks) followed(path) else path), followLinks)
}
