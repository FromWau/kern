package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.entry
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.getOrNull
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The file system's lookups by path alone, as Node.js has them on macOS: what lies in a folder whose real path is
 * [pathMax] bytes or more is refused as too long. [past] is what a walk is given for it, and [asked] how often it was.
 */
internal class ByPathLookups(
    private val past: WalkLookups?,
    private val pathMax: Int = hostPathMaxBytes,
) : WalkLookups by SystemLookups {
    var asked = 0
        private set

    override val pastLimit: WalkLookups?
        get() {
            asked++
            return past
        }

    private fun isTooLong(path: Path): Boolean = when (val real = SystemLookups.realPath(path)) {
        is Result.Success -> real.value.toString().encodeToByteArray().size >= pathMax
        is Result.Error -> real.isTooLong()
    }

    private fun <T> look(
        path: Path,
        at: Path = path,
        answer: () -> Result<T, FileError.LookupError>,
    ): Result<T, FileError.LookupError> =
        if (isTooLong(at)) Err(FileError.Inaccessible(path, SystemCause.NameTooLong, null)) else answer()

    private fun refuse(path: Path) {
        if (isTooLong(path)) throw OsCallFailure(SystemCause.NameTooLong, path, "too long")
    }

    override fun openFolder(
        path: Path,
        followLast: Boolean,
        toList: Boolean,
    ): OpenFolder? = null

    override fun isLink(path: Path): Result<Boolean, FileError.LookupError> =
        look(path, at = path.folderOrDot()) { SystemLookups.isLink(path) }

    override fun realOrNull(path: Path): Path? = realPath(path).getOrNull()

    override fun realPath(path: Path): Result<Path, FileError.LookupError> =
        look(path) { SystemLookups.realPath(path) }

    override fun info(path: Path): Result<FileInfo, FileError.LookupError> = look(path) { SystemLookups.info(path) }

    override fun ownInfo(path: Path): Result<FileInfo, FileError.LookupError> =
        look(path, at = path.folderOrDot()) { SystemLookups.ownInfo(path) }

    override fun linkTarget(path: Path): Path {
        refuse(path.folderOrDot())
        return SystemLookups.linkTarget(path)
    }

    override fun resolvedFrom(
        folder: RealFolder,
        link: Path,
    ): Resolved? = if (isTooLong(link)) null else SystemLookups.resolvedFrom(folder, link)

    override fun list(path: Path): Result<List<Path>, FileError> {
        if (isTooLong(path)) return Err(FileError.Inaccessible(path, SystemCause.NameTooLong, null))
        return SystemLookups.list(path)
    }

    override fun openFile(
        path: Path,
        followLinks: Boolean,
    ): FileSource {
        refuse(path)
        return SystemLookups.openFile(path, followLinks)
    }
}

/** The lookups that hold folders open here for a walk by paths, or null where none do. */
internal val pastLimitHere: WalkLookups? =
    if (testHostOs == HostOs.Linux && foldersHeldOpen) PastLimitLookups(::openFolder) else null

/** What a walk by paths makes of a folder past PATH_MAX once it may hold folders open for it. */
class WalkPastPathMaxByPathTest : WalkPastPathMaxTest() {
    override val lookups: WalkLookups? = pastLimitHere?.let(::ByPathLookups)

    override fun ignoringCase(tellsListedNames: Boolean): WalkLookups? =
        pastLimitHere?.let { ByPathLookups(IgnoringCase(it, tellsListedNames)) }
}

class WalkPastLimitTest {
    private val dir = newTempDir()
    private val links = TestLinks()
    private val name = "d".repeat(200)
    private val upper = dir / "upper"
    private val lower = dir / "lower"
    private val levels = foldersUnderPathMax(upper, name)
    private val lowerMoved = chain(upper) / "lower"

    private fun chain(from: Path): Path = (1..levels).fold(from) { path, _ -> path / name }

    @AfterTest
    fun cleanUp() {
        if (followedExists(lowerMoved)) fileCalls.move(lowerMoved, lower)
        links.removeAll()
        dir.deleteTree()
    }

    /** Makes `root/deep`, a link to a folder past PATH_MAX that holds `f` and the link `l` to it; answers `root`. */
    private fun rootWithDeepLink(): Path {
        createDirectoriesRaw(chain(upper))
        createDirectoriesRaw(chain(lower))
        (chain(lower) / "f").writeRaw("content")
        links.make(chain(lower) / "l", Path("f"))
        fileCalls.move(lower, lowerMoved)
        links.make(dir / "hop", chain(upper))
        createDirectoriesRaw(dir / "root")
        links.make(dir / "root" / "deep", dir / "hop" / "lower" / Path(name, *Array(levels - 1) { name }))
        return dir / "root"
    }

    private fun Path.steps(
        lookups: WalkLookups,
        symlinks: Symlinks = Symlinks.Anywhere,
        exclude: Set<Path> = emptySet(),
    ): Map<Path, Any?> = walkTopDownWith(lookups, symlinks, exclude).assertSuccess().associate { step ->
        when (step) {
            is Result.Success -> step.value.relative to ((step.value as? WalkEntry.Skipped)?.why ?: step.value::class)
            is Result.Error -> step.error.relative to (step.error.error as? FileError.Inaccessible)?.cause
        }
    }

    @Test
    fun `a walk of paths the system takes never asks for folders held open`() {
        createDirectoriesRaw(dir / "root" / "a")
        (dir / "root" / "a" / "f").writeRaw("f")
        if (anyLinkTargetHere) links.make(dir / "root" / "l", Path("a"))
        val lookups = ByPathLookups(past = null)

        for (symlinks in Symlinks.entries) {
            val file = (dir / "root").walkTopDownWith(lookups, symlinks, exclude = setOf(dir / "other"))
                .assertSuccess()
                .firstNotNullOf { it.getOrNull() as? WalkEntry.File }
            assertEquals("f", file.readText().assertSuccess())
        }

        assertEquals(0, lookups.asked)
    }

    @Test
    fun `where no folder can be held open what is too long stays refused`() {
        if (pastLimitHere == null) return println(NO_FOLDER_HELD)
        val root = rootWithDeepLink()
        val lookups = ByPathLookups(past = null)

        assertEquals(mapOf<Path, Any?>(Path("deep") to SystemCause.NameTooLong), root.steps(lookups))
        val refused = (root / "deep").walkTopDownWith(lookups).assertError<FileError.Inaccessible>()
        assertEquals(SystemCause.NameTooLong, refused.cause)
        assertTrue(lookups.asked > 0)
    }

    @Test
    fun `a file and a link in a folder too long to reach by its path are read`() {
        val past = pastLimitHere ?: return println(NO_FOLDER_HELD)
        val root = rootWithDeepLink()

        for (from in listOf(root, root / "deep")) {
            val files = from.walkTopDownWith(ByPathLookups(past), Symlinks.Anywhere).assertSuccess()
                .mapNotNull { it.assertSuccess() as? WalkEntry.File }
                .toList()
            assertEquals(listOf(OsString("f"), OsString("l")), files.map { it.path.nameOrEmpty() }.sorted())
            for (file in files) assertEquals("content", file.readText().assertSuccess(), "${file.path}")
        }
        val links = (root / "deep").walkTopDownWith(ByPathLookups(past), Symlinks.AsLinks).assertSuccess()
            .mapNotNull { it.assertSuccess() as? WalkEntry.Link }
        assertEquals(listOf(Path("f")), links.map { it.target }.toList())
    }

    @Test
    fun `a file whose way is too long is the root of a walk`() {
        val past = pastLimitHere ?: return println(NO_FOLDER_HELD)
        val deep = rootWithDeepLink() / "deep"

        for (file in listOf(deep / "f", deep / "l")) {
            val entry = file.walkTopDownWith(ByPathLookups(past)).assertSuccess().single().assertSuccess()
            assertEquals("content", (entry as WalkEntry.File).readText().assertSuccess())
            assertEquals(file == deep / "l", entry.viaLink)
        }
    }

    @Test
    fun `folders held open that tell the root by another path are not used`() {
        val past = pastLimitHere ?: return println(NO_FOLDER_HELD)
        val root = rootWithDeepLink()
        val other = placing(past) { it?.let { place -> Path("/second").entry(place.nameOrEmpty()) } }

        assertEquals(mapOf<Path, Any?>(Path("deep") to SystemCause.NameTooLong), root.steps(ByPathLookups(other)))
    }

    @Test
    fun `folders held open that tell an excluded one by another path are not used`() {
        val past = pastLimitHere ?: return println(NO_FOLDER_HELD)
        val root = rootWithDeepLink()
        val real = upper.realPath().assertSuccess()
        val other = placing(past) { place -> if (place == real) real.folderOrDot() / "UPPER" else place }

        val seen = root.steps(ByPathLookups(other), exclude = setOf(upper))
        assertEquals(mapOf<Path, Any?>(Path("deep") to SystemCause.NameTooLong), seen)
        assertEquals(WalkSkip.Excluded, root.steps(ByPathLookups(past), exclude = setOf(upper))[Path("deep")])
    }

    @Test
    fun `what a folder held open saw is opened as it saw it where its path leads nowhere`() {
        val past = pastLimitHere ?: return println(NO_FOLDER_HELD)
        val root = rootWithDeepLink()
        createDirectoriesRaw(dir / "short" / "Kept")
        (dir / "short" / "Kept" / "in").writeRaw("in Kept")
        (dir / "short" / "Other").writeRaw("other")
        // Looked at after the link too long to follow, so in the root held open, which takes a name in any case.
        links.make(root / "toFile", Path("..", "short", "OTHER"))
        links.make(root / "toFolder", Path("..", "short", "KEPT"))

        // Something is excluded, so the walk asks where the file is that a link leads to.
        createDirectoriesRaw(dir / "excluded")

        for (tellsListedNames in listOf(false, true)) {
            val lookups = ByPathLookups(IgnoringCase(past, tellsListedNames))
            val read = root.walkTopDownWith(lookups, Symlinks.Anywhere, setOf(dir / "excluded")).assertSuccess()
                .mapNotNull { it.getOrNull() as? WalkEntry.File }
                .associate { it.relative to it.readText().getOrNull() }

            assertEquals("other", read[Path("toFile")])
            assertEquals("in Kept", read[Path("toFolder", "in")])
        }
    }

    @Test
    fun `a link too long to follow only at its turn is entered by the folder held open that followed it`() {
        val past = pastLimitHere ?: return println(NO_FOLDER_HELD)
        val root = dir / "root"
        createDirectoriesRaw(root)
        createDirectoriesRaw(dir / "out")
        (dir / "out" / "f").writeRaw("f")
        val link = links.make(root / "l", Path("..", "out"))
        val lookups = TooLongAtItsTurn(ByPathLookups(past), link)

        val seen = root.steps(lookups)

        assertEquals(mapOf(Path("l") to WalkEntry.Folder::class, Path("l", "f") to WalkEntry.File::class), seen)
        assertEquals(2, lookups.followed)
        assertEquals(false, lookups.listed, "the link was listed by its path")
    }

    /** [system], which refuses to follow [link] the second time it is asked to, as too long, but not after. */
    private class TooLongAtItsTurn(
        private val system: WalkLookups,
        private val link: Path,
    ) : WalkLookups by system {
        var followed = 0
            private set

        /** Whether [link] was listed by its path. */
        var listed = false
            private set

        private var refuses = false

        override fun resolvedFrom(
            folder: RealFolder,
            link: Path,
        ): Resolved? {
            if (link != this.link || ++followed != 2) return system.resolvedFrom(folder, link)
            refuses = true
            return null
        }

        override fun realOrNull(path: Path): Path? =
            if (refuses && path == link) null else system.realOrNull(path)

        override fun info(path: Path): Result<FileInfo, FileError.LookupError> {
            if (!refuses || path != link) return system.info(path)
            refuses = false
            return Err(FileError.Inaccessible(path, SystemCause.NameTooLong, null))
        }

        override fun list(path: Path): Result<List<Path>, FileError> {
            if (path == link) listed = true
            return system.list(path)
        }
    }

    @Test
    fun `a link in a folder too long to reach is excluded by its own place where links are not followed`() {
        val past = pastLimitHere ?: return println(NO_FOLDER_HELD)
        val deep = rootWithDeepLink() / "deep"

        for (symlinks in listOf(Symlinks.AsLinks, Symlinks.NoLinks)) {
            val seen = deep.steps(ByPathLookups(past), symlinks, exclude = setOf(deep / "l"))
            assertEquals(mapOf(Path("f") to WalkEntry.File::class, Path("l") to WalkSkip.Excluded), seen, "$symlinks")
        }
    }

    @Test
    fun `a link to leave out that cannot be looked up for a moment fails the walk`() {
        val past = pastLimitHere ?: return println(NO_FOLDER_HELD)
        val deep = rootWithDeepLink() / "deep"

        for (symlinks in listOf(Symlinks.AsLinks, Symlinks.NoLinks)) {
            var refused = false
            val before = { call: HeldCall, path: Path ->
                if (!refused && call == HeldCall.StatusOf && path.nameOrEmpty() == OsString("l")) {
                    refused = true
                    throw OsCallFailure(SystemCause.TooManyOpenFiles, path, "too many open files")
                }
            }
            val lookups = ByPathLookups(PastLimitLookups(HookedFolders(before, system = past)::openFolder))

            val failed = deep.walkTopDownWith(lookups, symlinks, exclude = setOf(deep / "l"))

            assertTrue(refused)
            assertEquals(SystemCause.TooManyOpenFiles, failed.assertError<FileError.Inaccessible>().cause, "$symlinks")
        }
    }

    private fun placing(
        past: WalkLookups,
        place: (Path?) -> Path?,
    ): WalkLookups = HookedFolders(system = past, place = place)
}
