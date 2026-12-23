package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.path.entry
import com.fromwau.kern.path.printed
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.result.flatMap
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.map
import com.fromwau.kern.text.decodeUtf8
import kotlin.time.Instant

/**
 * Every entry under this path: each regular file as a [WalkEntry.File], each folder below the root the walk enters as a
 * [WalkEntry.Folder], each entry the walk passes over as a [WalkEntry.Skipped] saying why, and a [WalkFailure] for each
 * directory or entry below it that could not be read. Each directory's own entries come first, in name order, then its
 * subdirectories are walked, also in name order, each yielded as a [WalkEntry.Folder] just before its own entries, so
 * `a.txt`, `b/x` and `c.txt` walk as `a.txt`, `c.txt`, `b`, `b/x`. Name order compares code units, so `B.txt` comes
 * before `a.txt` and `.hidden` before both.
 *
 * ```kotlin
 * var total = 0L
 * for (step in root.walkTopDown(enter = { it.path.name != ".git" }).getOrElse { return warn(it) }) {
 *     val entry = step.getOrElse {
 *         warn(it.error)
 *         continue
 *     }
 *     when (entry) {
 *         is WalkEntry.File -> total += entry.size
 *         is WalkEntry.Folder, is WalkEntry.Link -> Unit
 *         is WalkEntry.Skipped -> println("passed over ${entry.relative}: ${entry.why}")
 *     }
 * }
 * ```
 *
 * The root is looked up, and a directory root listed, when this is called, so a root that cannot be walked is the
 * outer error; everything below it is read as the sequence is iterated. Iterating the sequence again walks afresh,
 * listing the root again, and a root that can no longer be listed is then the walk's one [WalkFailure]. A regular file
 * walks as itself, and a root that is a symlink is followed whatever [symlinks] says.
 *
 * [symlinks] says which symlinks below the root are followed, as [Symlinks] describes; by default those that lead to
 * a place inside the root; under [Symlinks.AsLinks] none is, and each is yielded as a [WalkEntry.Link]. A link that is
 * followed to a file is yielded as that file, unless [exclude] leaves it out, and one followed to a folder is entered
 * as that folder. An entry gone before the walk looks it up, or a folder gone before the walk lists it, is skipped as
 * [WalkSkip.Gone] instead of being yielded as a [WalkEntry.Folder]. A symlink whose links go round is skipped as
 * [WalkSkip.LinkLoop].
 *
 * Where links are followed, each link to a folder waits until every folder reached without one is walked, then they
 * are taken in the order the walk met them, so a folder inside the root is walked under its own path first. Under
 * [Symlinks.Inside], `alias -> assets` walks `assets` and what it holds, then yields `alias` as
 * [WalkSkip.AlreadyEntered] naming `assets`. A link to a folder not walked yet, such as one outside the root under
 * [Symlinks.Anywhere], is entered under its own name then, and the links to folders met below it join the end of
 * the line. [enter] is asked about such a link when its turn comes, and one into [exclude] is passed over where met.
 * A waiting link that is no link to a folder any more by its turn, such as one pointed at a file or removed, is
 * skipped as [WalkSkip.Changed] then, at that later point of the walk rather than among its folder's entries. The walk
 * holds one entry per link waiting.
 *
 * The walk looks at each entry once and never again. An entry that changes between the lookups of that one look is
 * skipped as [WalkSkip.Changed], and a folder is never listed through a link the walk did not follow: a folder swapped
 * for a link after the walk met it and before it is listed, a followed link pointed elsewhere by then, and a folder
 * whose folder above was swapped for a link are each skipped as [WalkSkip.Changed]. Another folder at the name by then
 * is walked in its place.
 *
 * On native Linux, macOS and iOS, on the JVM, and on Android and Node.js on Linux with `/proc` mounted, the walk holds
 * each folder open while it lists it and looks at its entries, so this holds while another program changes the tree
 * too. Elsewhere, as on Windows and WASI, it reaches each folder by its path, and a folder swapped for a link and back
 * between two of its lookups can show names and sizes from outside the root. A [WalkEntry.File] is read where the walk
 * saw it with [WalkEntry.File.openRead], under the same rules; its `path` leads wherever it does by then.
 *
 * @param exclude folders and files the walk leaves out, however they are reached: a folder below the root whose real
 *   path is one of them or below one is yielded as [WalkSkip.Excluded] and never read, and [enter] is not asked about
 *   it. A file whose real path is one of them, and a symlink to a file in one of them or below one, is yielded as
 *   [WalkSkip.Excluded] too, in every mode of [symlinks] that would yield it. Each is resolved as [realPath] does once,
 *   when this is called; one nothing is at excludes nothing. The root is always walked. Under [Symlinks.AsLinks] and
 *   [Symlinks.NoLinks], which follow no link, a symlink in [exclude] is resolved to its own place instead, the real
 *   path of its folder joined with its name, and a link whose own place is one of them or below one is yielded as
 *   [WalkSkip.Excluded], so what it leads to is still walked. Under the other modes it excludes what it leads to.
 * @param enter asked about each folder below the root that the walk would enter, as the [WalkEntry.Folder] it would
 *   yield, when the walk meets it among its parent's entries; a folder it answers false for is yielded as
 *   [WalkSkip.Refused] and never read, and one it accepts is yielded once the walk enters it. The root is never
 *   passed to it and is always walked. Where links are followed it is not asked about a folder already walked, and a
 *   folder it refuses counts as not walked, so a later path to the same folder is asked again. Where folders are
 *   held open, the folder above is open while this runs. A throw from this block is not caught, and ends the iteration.
 * @return the entries; [FileError.NotFound] or [FileError.Inaccessible] when the root cannot be looked up or listed,
 *   [FileError.UnlistableName] when it holds a name this runtime cannot list, as on wasmtime,
 *   [FileError.NotRegularFile] when it is a FIFO, device or socket, [FileError.NotADirectory] when a folder root was
 *   swapped for a file before it could be listed, or, for a path in [exclude], why it could not be
 *   resolved or its folder not listed. A path nothing is at is no error. Nor is a folder this user may not list, unless
 *   the path may spell the root there in another way and nothing tells.
 */
public fun Path.walkTopDown(
    symlinks: Symlinks = Symlinks.Inside,
    exclude: Set<Path> = emptySet(),
    enter: (WalkEntry.Folder) -> Boolean = { true },
): Result<Sequence<Result<WalkEntry, WalkFailure>>, FileError> =
    walkTopDownWith(SystemLookups, symlinks, exclude, enter)

/** [walkTopDown], with each entry looked at through [lookups]. */
internal fun Path.walkTopDownWith(
    lookups: WalkLookups,
    symlinks: Symlinks = Symlinks.Inside,
    exclude: Set<Path> = emptySet(),
    enter: (WalkEntry.Folder) -> Boolean = { true },
): Result<Sequence<Result<WalkEntry, WalkFailure>>, FileError> {
    val direct = lookups.info(this)
    val past = if (direct.isTooLong()) lookups.pastLimitFor(this) else null
    val through = past ?: lookups
    val found = when (val looked = past?.info(this) ?: direct) {
        is Result.Success -> looked.value
        is Result.Error -> return looked
    }
    val excluded = when (val resolved = exclude.realPaths(this, through, linksByPlace = !symlinks.followsLinks())) {
        is Result.Success -> resolved.value
        is Result.Error -> return resolved
    }
    val rules = WalkRules(symlinks, excluded, enter, through)
    return when (found.type) {
        FileType.Regular -> {
            val isLink = when (val asked = through.isLink(this)) {
                is Result.Success -> asked.value
                is Result.Error -> return asked
            }
            val seen = SeenFile(this, this, this, viaLink = isLink) { true }
            val file = fileEntry(Path("").entry(nameOrEmpty()), found, seen.viaLink)
            Ok(sequenceOf(Ok(file.also { it.openSeen = { seen.openAsRoot(through) } })))
        }
        FileType.Directory -> walkFrom(this, rules)
        else -> Err(FileError.NotRegularFile(this, found.type))
    }
}

/**
 * The real path of each of these that something is at, or the first error resolving one gave otherwise. With
 * [linksByPlace], a symlink stands for its own place, the real path of its folder joined with its name. [root] is that
 * of the walk they are left out of.
 */
private fun Set<Path>.realPaths(
    root: Path,
    lookups: WalkLookups,
    linksByPlace: Boolean,
): Result<Set<Path>, FileError> {
    val places = mutableSetOf<Path>()
    val asGiven = mutableMapOf<WalkLookups, MutableMap<Path, Path>>()
    val spelling = ListedSpelling(lookups, tellsAll = true) { lookups.realOrUntold(root) ?: root }
    for (path in this) {
        val direct = lookups.excludedPlaces(path, spelling, linksByPlace)
        val past = if (direct.isTooLong()) lookups.pastLimitFor(path) else null
        when (val resolved = past?.excludedPlaces(path, spelling, linksByPlace) ?: direct) {
            is Result.Success -> {
                places += resolved.value.places
                resolved.value.asGiven.associateWithTo(asGiven.getOrPut(past ?: lookups) { mutableMapOf() }) { path }
            }
            is Result.Error -> if (resolved.error !is FileError.NotFound) return Err(resolved.error.about(path))
        }
    }
    for ((val by = key, val given = value) in asGiven) places += by.spellingsOf(given).getOrElse { return Err(it) }
    return Ok(places)
}

/** Where [path], to be left out of a walk, is; with [linksByPlace] a symlink there is not followed. */
private fun WalkLookups.excludedPlaces(
    path: Path,
    spelling: ListedSpelling,
    linksByPlace: Boolean,
): Result<PlacesFound, FileError.LookupError> {
    // Refused first, so a native lookup never reads a path holding a NUL as the shorter one before it.
    val byPlace = if (linksByPlace && path.refusedPath() == null) isLink(path) else Ok(false)
    if (byPlace is Result.Error) return byPlace
    return if (byPlace == Ok(true)) ownPlaces(path, spelling) else placesOf(path, spelling)
}

/** Where the symlink [link] itself is: each real path of the folder it is in, joined with its name. */
private fun WalkLookups.ownPlaces(
    link: Path,
    spelling: ListedSpelling,
): Result<PlacesFound, FileError.LookupError> =
    placesOf(link.folderOrDot(), spelling).map { above ->
        val own = above.places.mapTo(mutableSetOf()) { it.entry(link.nameOrEmpty()) }
        PlacesFound(own, asGiven = own)
    }

/** Whether a walk in this mode follows a link, rather than passing it over or yielding it as one. */
private fun Symlinks.followsLinks(): Boolean = this == Symlinks.Inside || this == Symlinks.Anywhere

/** The lookups a walk makes of each entry it lists, which a test can count or make a change between. */
internal interface WalkLookups {
    /** Whether a real path has each name as its folder lists it, rather than as it was asked for. */
    val tellsListedNames: Boolean get() = true

    /** The folder the system tells the place of an open folder below, though what is there has a plainer path too. */
    val secondRoot: Path? get() = null

    /**
     * Whether [path] is itself a symlink, false where nothing is there or it ends in a separator. A lookup that failed
     * is never read as no link, which would leave in a link named to be left out.
     */
    fun isLink(path: Path): Result<Boolean, FileError.LookupError>

    /** What [path] leads to, as [Path.info] reads it. */
    fun info(path: Path): Result<FileInfo, FileError.LookupError>

    /** What is at [path] itself, as [Path.info] reads it but describing a symlink there as the link. */
    fun ownInfo(path: Path): Result<FileInfo, FileError.LookupError>

    /** What the symlink [path] holds, as [readLink] reads it, throwing why it cannot be read. */
    fun linkTarget(path: Path): Path

    /** What [realPath] answers for [path], or null where it cannot tell. */
    fun realOrNull(path: Path): Path?

    /** The folder at [path] held open, as [openFolder] opens it, or null to walk by paths. */
    fun openFolder(
        path: Path,
        followLast: Boolean,
        toList: Boolean,
    ): OpenFolder? = null

    /** Where [link], a symlink in [folder], resolves to, as [resolvedFrom] works it out; null if it cannot tell. */
    fun resolvedFrom(
        folder: RealFolder,
        link: Path,
    ): Resolved? = null

    /**
     * What tells what is at [path] itself from any other file: null for a link, for nothing, or where the system has no
     * such key. A lookup that failed is never read as none, which would tell an excluded file from itself.
     */
    fun ownKey(path: Path): Result<FileKey?, FileError.LookupError> = Ok(null)

    /** The real path of [path], as [Path.realPath] answers it. */
    fun realPath(path: Path): Result<Path, FileError.LookupError>

    /** The entries of the folder [path], as [Path.list] gives them. */
    fun list(path: Path): Result<List<Path>, FileError>

    /** The file at [path] opened for reading, a link at its name followed only with [followLinks]. */
    fun openFile(
        path: Path,
        followLinks: Boolean,
    ): FileSource = openFileSource(path, followLinks)

    /**
     * The lookups for what these refuse as too long by its path, though the path itself is within the limit: they hold
     * folders open. Null where there are none. Asking may load them, so it is asked only after such a refusal.
     */
    val pastLimit: WalkLookups? get() = null
}

/** [WalkLookups.isLink] of this path, [ownType] looking up what is at it, null for nothing. */
private fun Path.isLink(ownType: () -> FileType?): Result<Boolean, FileError.LookupError> = try {
    Ok(!hasTrailingSeparator && ownType() == FileType.Symlink)
} catch (e: Exception) {
    if (e.ioCause() == SystemCause.NotFound) Ok(false) else Err(lookupFailure(e))
}

/** [WalkLookups.pastLimit] for [path], or null where [path] itself passes the limit, which no lookup takes. */
internal fun WalkLookups.pastLimitFor(path: Path): WalkLookups? =
    if (path.encodedBytes().size < PATH_MAX_BYTES) pastLimit else null

/** The lookups of the file system itself. */
internal object SystemLookups : WalkLookups {
    // Linux's realpath and kern's own under WASI repeat the name asked for where its folder ignores case.
    override val tellsListedNames: Boolean = hostOs == HostOs.Windows || hostOs is HostOs.Apple

    override fun isLink(path: Path): Result<Boolean, FileError.LookupError> =
        path.isLink { ownFileTypeAt(path) }

    override fun info(path: Path): Result<FileInfo, FileError.LookupError> = path.info()

    override fun ownInfo(path: Path): Result<FileInfo, FileError.LookupError> {
        path.refusedPath()?.let { return it }
        return try {
            Ok(ownFileInfoAt(path))
        } catch (e: Exception) {
            path.inaccessibleUnlessGone(e)
        }
    }

    override fun linkTarget(path: Path): Path = readLink(path)

    override fun realOrNull(path: Path): Path? = realPathOrNull(path)

    override fun resolvedFrom(
        folder: RealFolder,
        link: Path,
    ): Resolved? = com.fromwau.kern.fs.resolvedFrom(folder, link)

    override val secondRoot: Path? = if (hostOs is HostOs.Apple) Path("/System/Volumes/Data") else null

    override fun openFolder(
        path: Path,
        followLast: Boolean,
        toList: Boolean,
    ): OpenFolder? = com.fromwau.kern.fs.openFolder(path, followLast, toList)

    override fun ownKey(path: Path): Result<FileKey?, FileError.LookupError> {
        // A link's key is that of what it leads to on some systems.
        if (isLink(path).getOrElse { return Err(it) }) return Ok(null)
        return try {
            Ok(fileKeyAt(path))
        } catch (e: Exception) {
            if (e.ioCause() == SystemCause.NotFound) Ok(null) else Err(path.lookupFailure(e))
        }
    }

    override fun realPath(path: Path): Result<Path, FileError.LookupError> = path.realPath()

    override fun list(path: Path): Result<List<Path>, FileError> = path.list()

    override val pastLimit: WalkLookups? by lazy { foldersPastLimitOrNull()?.let(::PastLimitLookups) }
}

/**
 * The lookups of the file system that reach what they look up in its folder, held open through [opener], so the length
 * of the way there does not count. The [opener] tells each place as [realPath] does.
 */
internal class PastLimitLookups(private val opener: FolderOpener) : WalkLookups by SystemLookups {
    override val secondRoot: Path? = null

    override val pastLimit: WalkLookups? = null

    override fun openFolder(
        path: Path,
        followLast: Boolean,
        toList: Boolean,
    ): OpenFolder? = opener(path, followLast, toList)

    override fun info(path: Path): Result<FileInfo, FileError.LookupError> = lookedUp(path) {
        // Only a folder answers to a path that ends in a separator.
        if (path.hasTrailingSeparator) {
            held(path).use { it.status().info }
        } else {
            held(path.folderOrDot()).use { it.infoThrough(path.nameOrEmpty()) }
        }
    }

    override fun ownInfo(path: Path): Result<FileInfo, FileError.LookupError> =
        if (path.hasTrailingSeparator) info(path) else lookedUp(path) { ownInfoIn(path) }

    override fun isLink(path: Path): Result<Boolean, FileError.LookupError> = path.isLink { ownInfoIn(path).type }

    override fun openFile(
        path: Path,
        followLinks: Boolean,
    ): FileSource {
        val folder = held(path.folderOrDot())
        val file = folder.closedOnFailure { folder.openFile(path.nameOrEmpty(), followLinks, about = path) }
        return SourceInFolder(file, folder)
    }

    private fun ownInfoIn(path: Path): FileInfo =
        held(path.folderOrDot()).use { it.statusOf(path.nameOrEmpty()).info }

    private fun held(folder: Path): OpenFolder = opener(folder, true, false) ?: error(NONE_HELD)

    private fun lookedUp(
        path: Path,
        look: () -> FileInfo,
    ): Result<FileInfo, FileError.LookupError> = path.refusedPath() ?: try {
        Ok(look())
    } catch (e: Exception) {
        Err(path.lookupFailure(e))
    }
}

/**
 * What a walk was asked to do with links, which folders it was told to leave out and which to [enter], and the
 * [lookups] it makes of each entry.
 */
private class WalkRules(
    val symlinks: Symlinks,
    exclude: Set<Path>,
    val enter: (WalkEntry.Folder) -> Boolean,
    val lookups: WalkLookups,
) {
    val excluded: Set<Path> = exclude.mapTo(mutableSetOf()) { it.inOneForm() }

    /** Why the walk does not enter [folder], which is at [place], or null when it does. */
    fun refusal(
        folder: WalkEntry.Folder,
        place: Path,
    ): WalkSkip? = when {
        isExcluded(place) -> WalkSkip.Excluded
        !enter(folder) -> WalkSkip.Refused
        else -> null
    }

    /** The names of what is excluded, which a file that is no link must have to be one of them. */
    val excludedNames = excluded.mapTo(mutableSetOf()) { it.nameOrEmpty() }

    /** Whether [place] is excluded itself. */
    fun isExcludedItself(place: Path): Boolean = place.inOneForm() in excluded

    /** Whether [place] is excluded itself or below what is. */
    fun isExcluded(place: Path): Boolean = place.inOneForm().let { at -> excluded.any { at.startsWith(it) } }
}

/** One entry [walkTopDown] reached, at [path]: a folder root joined with [relative], or a file root itself. */
public sealed interface WalkEntry {
    public val path: Path

    /** Where [path] sits below the root, as the walk reached it; never empty, and a file root's own name. */
    public val relative: Path

    /**
     * A regular file, or a symlink to one, as the walk found it: [size] bytes, last written at [modifiedAt], and
     * [viaLink] when [path] is a symlink that leads to the file. All three are a snapshot of when the walk reached the
     * entry, and [size] and [modifiedAt] are those of the file a link leads to, as [info] reads them.
     */
    public data class File(
        override val path: Path,
        override val relative: Path,
        val size: Long,
        val modifiedAt: Instant,
        val viaLink: Boolean,
    ) : WalkEntry {
        /** Opens the file where the walk saw it; null for one no walk yielded, which is read by [path]. */
        internal var openSeen: (() -> Result<FileSource, FileError>)? = null

        /**
         * Opens the file for reading where the walk saw it. A folder or the file itself swapped for a link since then
         * is never followed, as reading [path] would, so under [Symlinks.Inside], [Symlinks.AsLinks] and
         * [Symlinks.NoLinks] what is read is inside the root the walk was given. Another file there by now, or one in
         * another folder there, is read in its place. Where the walk holds no folder open, as [walkTopDown] says, all
         * this is asked before and after the open, and a swap undone in between goes unnoticed.
         *
         * The entry of a root that is a file itself is opened by its [path], no link followed at its name unless one
         * was there when the walk was made. An entry made by its constructor or `copy` is read by its [path], wherever
         * that leads.
         *
         * @return the open file; [FileError.NotFound] when it is gone, or its folder was moved or removed;
         *   [FileError.NotRegularFile] when a link or anything else that is no file is there by now;
         *   [FileError.FolderReplaced] when its folder is a link or a file by now; or [FileError.Inaccessible].
         */
        public fun openRead(): Result<ReadFile, FileError> = openSource().map { SourceReadFile(path, it) }

        /** The whole file, opened as [openRead] opens it; [FileError.TooLarge] when it holds more than [maxBytes]. */
        public fun readBytes(maxBytes: Long? = null): Result<ByteArray, FileError> =
            openSource().flatMap { path.readOpened(it, maxBytes) }

        /** [readBytes] as UTF-8 text; bytes that are not valid UTF-8 read as U+FFFD. */
        public fun readText(maxBytes: Long? = null): Result<String, FileError> =
            readBytes(maxBytes).map { it.decodeUtf8() }

        internal fun openSource(): Result<FileSource, FileError> = openSeen?.invoke() ?: path.openSource()

        override fun toString(): String = printed(
            "File",
            "path" to path,
            "relative" to relative,
            "size" to size,
            "modifiedAt" to modifiedAt,
            "viaLink" to viaLink,
        )
    }

    /**
     * A folder below the root, or a symlink to one, that the walk enters: yielded just before its own entries, and
     * what the walk's `enter` predicate is asked about before that. The root itself is never yielded.
     */
    public data class Folder(
        override val path: Path,
        override val relative: Path,
    ) : WalkEntry {
        override fun toString(): String = printed("Folder", "path" to path, "relative" to relative)
    }

    /**
     * A symlink, which only [Symlinks.AsLinks] yields, with its [target] as the link holds it: a relative one is read
     * from the link's folder. The walk neither follows it nor looks at what it leads to, which may be nothing.
     */
    public data class Link(
        override val path: Path,
        override val relative: Path,
        val target: Path,
    ) : WalkEntry {
        override fun toString(): String = printed("Link", "path" to path, "relative" to relative, "target" to target)
    }

    /** An entry the walk passed over without reading or entering it, for the reason [why] gives. */
    public data class Skipped(
        override val path: Path,
        override val relative: Path,
        val why: WalkSkip,
    ) : WalkEntry {
        override fun toString(): String = printed("Skipped", "path" to path, "relative" to relative, "why" to why)
    }
}

/**
 * What [walkTopDown] could not read at [path], an entry or a folder [relative] below the root, for what [error] says.
 * [path] is the root joined with [relative], as a [WalkEntry]'s is, so `dst / failure.relative` is where the copy of
 * it would go. [relative] is empty only for the root itself, when iterating the walk again finds it can no longer be
 * listed.
 */
public data class WalkFailure(
    val path: Path,
    val relative: Path,
    val error: FileError,
) : ResultError {
    override fun toString(): String = printed("WalkFailure", "path" to path, "relative" to relative, "error" to error)
}

/** Why [walkTopDown] passed over an entry. */
public sealed interface WalkSkip {
    /** A symlink whose target is missing, or a chain of links ending in one. */
    public data object DanglingLink : WalkSkip

    /** A symlink whose chain of links goes round, or runs longer than the system follows, so it leads nowhere. */
    public data object LinkLoop : WalkSkip

    /** Nothing was there any more when the walk looked the listed entry up, or listed the folder it had found. */
    public data object Gone : WalkSkip

    /** Neither a file to read nor a folder to enter: a FIFO, device, socket, or what [type] says. */
    public data class NotFileOrFolder(val type: FileType) : WalkSkip

    /**
     * A link to a folder the walk already walked under the first path that reached it, [firstRelative] below the
     * root, or null when that folder is the root itself. A folder inside the root is walked under its own path before
     * any link to it, so [firstRelative] is that path unless the walk reached the folder only through a link.
     */
    public data class AlreadyEntered(val firstRelative: Path?) : WalkSkip {
        override fun toString(): String = printed("AlreadyEntered", "firstRelative" to firstRelative)
    }

    /**
     * A folder in the walk's `exclude` or below one, a file in it, or a symlink to a file in or below one; under
     * [Symlinks.AsLinks] and [Symlinks.NoLinks], a symlink `exclude` names by its own place.
     */
    public data object Excluded : WalkSkip

    /** A folder the walk's `enter` predicate refused. */
    public data object Refused : WalkSkip

    /**
     * A symlink, to a folder or a file, that [Symlinks.Inside] passes over, since it leads outside the root; or, in a
     * [mirrorTo] report, a link [Symlinks.AsLinks] yielded that was not made, since its target leads out by its names.
     */
    public data object LeadsOutside : WalkSkip

    /** A symlink, whatever it leads to, which [Symlinks.NoLinks] passes over. */
    public data object Link : WalkSkip

    /**
     * The entry changed while the walk looked at it, such as a folder swapped for a link, or a link that is no link any
     * more, so the walk passed over it rather than mix two answers. Walk again, or watch the folder, to see what it
     * became.
     */
    public data object Changed : WalkSkip
}

/**
 * The walk under [root], listed now: the first iteration looks up the names of this listing in whatever folder is at
 * [root] by then, and each later one lists [root] again.
 */
private fun walkFrom(
    root: Path,
    rules: WalkRules,
): Result<Sequence<Result<WalkEntry, WalkFailure>>, FileError> = listRoot(root, rules.lookups).map { listed ->
    var callTime: List<Path>? = listed.entries
    Sequence {
        val entries = callTime
        callTime = null
        val reach = if (listed.held) {
            HeldReach(root, rules.lookups, rules.excluded)
        } else {
            PathThenHeldReach(root, rules.lookups, rules.excluded)
        }
        Walk(root, rules, reach).steps(entries).iterator()
    }
}

/** One iteration of the walk under [root], reaching its folders by [reach]. */
private class Walk(
    private val root: Path,
    private val rules: WalkRules,
    private val reach: WalkReach,
) {
    /** The folders judged to be entered, in the order they are. */
    private val pending = ArrayDeque<Judged>()

    // In the order met, taken once no real folder is left, so a folder is walked under its own path before any link
    // reaches it.
    private val linkedFolders = ArrayDeque<PendingLink>()

    /**
     * Where each folder walked so far really is, [inOneForm], and the relative path it was walked under, null for the
     * root, so one reached again through a link is recognised. Null where no link is followed: nothing else reaches a
     * folder twice.
     */
    private var entered: MutableMap<Path, Path?>? = null

    /** The folder a followed link has to stay in, or null for none. */
    private var linksStayIn: Path? = null

    fun steps(callTime: List<Path>?): Sequence<Result<WalkEntry, WalkFailure>> = sequence {
        val folder = reach.root().getOrElse {
            yield(Err(WalkFailure(root, Path(""), it)))
            return@sequence
        }
        val place = folder.place
        entered = if (rules.symlinks.followsLinks()) mutableMapOf(place.inOneForm() to null) else null
        linksStayIn = place.takeIf { rules.symlinks == Symlinks.Inside }
        yieldSteps(looked(folder, entry = null, listed = callTime))
        while (true) {
            val next = pending.removeFirstOrNull()
            if (next == null) {
                val link = linkedFolders.removeFirstOrNull() ?: break
                atItsTurn(link)?.let { yield(it) }
                continue
            }
            when (val opening = next.reachedBy.open(next.entry, next.place, next.viaLink)) {
                is FolderOpening.Open -> yieldSteps(looked(opening.folder, next.entry, listed = null))
                is FolderOpening.Failed -> {
                    yield(Ok(next.entry))
                    yield(Err(WalkFailure(next.entry.path, next.entry.relative, opening.error)))
                }
                is FolderOpening.Skipped -> {
                    entered?.remove(next.place.inOneForm())
                    yield(Ok(WalkEntry.Skipped(next.entry.path, next.entry.relative, opening.why)))
                }
            }
        }
    }

    private suspend fun SequenceScope<Result<WalkEntry, WalkFailure>>.yieldSteps(looked: Looked) {
        yieldAll(looked.yielded)
        // What enter threw ends the walk only once what was judged before it is yielded.
        looked.thrown?.let { throw it }
        pending.addAll(0, looked.subdirectories)
    }

    /**
     * What the walk yields for [folder], entered as [entry], null for the root, from the entries [listed] or its own
     * listing. It is closed before anything is yielded, since a caller may stop iterating at any yield and a sequence
     * it stops never closes what it holds.
     */
    private fun looked(
        folder: WalkFolder,
        entry: WalkEntry.Folder?,
        listed: List<Path>?,
    ): Looked = folder.use {
        val relative = entry?.relative ?: Path("")
        val yielded = mutableListOf<Result<WalkEntry, WalkFailure>>()
        val children = listed ?: folder.list().getOrElse { error ->
            // A folder below the root gone since its lookup is passed over; the root's own error stays the walk's.
            if (entry != null && error is FileError.NotFound) {
                yielded += Ok(WalkEntry.Skipped(entry.path, relative, WalkSkip.Gone))
            } else {
                if (entry != null) yielded += Ok(entry)
                yielded += Err(WalkFailure(entry?.path ?: root, relative, error))
            }
            return Looked(yielded, emptyList(), thrown = null)
        }
        if (entry != null) yielded += Ok(entry)
        val subdirectories = mutableListOf<Judged>()
        val thrown = try {
            for (child in children) {
                val childRelative = relative.entry(child.nameOrEmpty())
                when (val step = folder.stepAt(child, childRelative)) {
                    is WalkStep.Folder -> subdirectories += step.judged(folder.reachedBy)
                    is WalkStep.LinkedFolder -> {
                        linkedFolders += PendingLink(step.entry, entry?.path ?: root, folder.place, folder.reachedBy)
                    }
                    is WalkStep.Yielded -> yielded += step.yielded(child, childRelative, folder.reachedBy)
                }
            }
            null
        } catch (e: Throwable) {
            e
        }
        Looked(yielded, subdirectories, thrown)
    }

    /** Judges the waiting [link] again, answering what to yield for it, or null when its folder is entered next. */
    private fun atItsTurn(link: PendingLink): Result<WalkEntry, WalkFailure>? {
        (val path, val relative) = link.entry
        var reachedBy = link.reachedBy
        val step = when (val opening = reachedBy.openAgain(link.folder, link.place)) {
            is FolderOpening.Open -> opening.folder.use { folder ->
                folder.stepAt(path, relative, deferLinks = false).also { reachedBy = folder.reachedBy }
            }
            is FolderOpening.Failed -> WalkStep.Failed(opening.error)
            is FolderOpening.Skipped -> WalkStep.Skip(WalkSkip.Changed)
        }
        return when (step) {
            is WalkStep.Folder if step.viaLink -> {
                pending.addFirst(step.judged(reachedBy))
                null
            }
            is WalkStep.LinkedFolder -> error("a link to a folder is judged when the walk comes back to it")
            is WalkStep.Yielded if step.isOfALinkToAFolder() -> step.yielded(path, relative, reachedBy)
            else -> Ok(WalkEntry.Skipped(path, relative, WalkSkip.Changed))
        }
    }

    /**
     * What the walk does with [entry] in this folder, found at [relative] below the root. What it is and whether it is
     * a symlink come from one lookup of the entry itself; a link that is followed is then judged by where it leads and
     * read there. With [deferLinks], a link to a folder is a [WalkStep.LinkedFolder] unless it is excluded.
     */
    private fun WalkFolder.stepAt(
        entry: Path,
        relative: Path,
        deferLinks: Boolean = true,
    ): WalkStep {
        val own = own(entry).getOrElse { return it.failedLookupStep() }
        val at = place.entry(entry.nameOrEmpty())
        val file = WalkStep.File(own, viaLink = false, SeenFile(entry, at, at, viaLink = false, ::mayReadAt))
        return when (own.type) {
            FileType.Symlink -> linkStep(entry, relative, at, deferLinks)
            FileType.Regular -> when {
                // By name first, so a file no excluded path could be is asked nothing more.
                entry.nameOrEmpty() !in rules.excludedNames -> file
                becameLink(entry).getOrElse { return WalkStep.Failed(it) } -> WalkStep.Skip(WalkSkip.Changed)
                rules.isExcludedItself(at) -> WalkStep.Skip(WalkSkip.Excluded)
                else -> file
            }
            FileType.Directory -> folderStep(WalkEntry.Folder(entry, relative), at, viaLink = false)
            else -> WalkStep.Skip(WalkSkip.NotFileOrFolder(own.type))
        }
    }

    /** What the walk does with the symlink [entry], itself at [linkPlace]. */
    private fun WalkFolder.linkStep(
        entry: Path,
        relative: Path,
        linkPlace: Path,
        deferLinks: Boolean,
    ): WalkStep {
        if (!rules.symlinks.followsLinks()) {
            return when {
                rules.isExcluded(linkPlace) -> WalkStep.Skip(WalkSkip.Excluded)
                rules.symlinks == Symlinks.NoLinks -> WalkStep.Skip(WalkSkip.Link)
                else -> linkItself(entry)
            }
        }
        val byPlace = linksStayIn != null || rules.excluded.isNotEmpty()
        val led = when (val followed = follow(entry, placeFiles = byPlace)) {
            is Followed.Led -> followed
            is Followed.Failed -> return followed.error.failedFollowStep()
            Followed.Dangling -> return WalkStep.Skip(WalkSkip.DanglingLink)
            Followed.Changed -> return WalkStep.Skip(WalkSkip.Changed)
        }
        val isFolder = led.info.type == FileType.Directory
        val landed = led.place?.let { place ->
            if (staysIn(place)) reachedBy.asListed(place).getOrElse { return it.failedFollowStep() } else place
        }
        // Where a link leads decides whether it stays in, is excluded or was walked already, so one is not followed
        // where that cannot be told.
        if (landed == null && (byPlace || isFolder)) return checkNotNull(led.unplaced).failedFollowStep()
        if (landed != null && !staysIn(landed)) return WalkStep.Skip(WalkSkip.LeadsOutside)
        val excluded = landed != null && rules.isExcluded(landed)
        val folder = WalkEntry.Folder(entry, relative)
        return when {
            excluded && (isFolder || led.info.type == FileType.Regular) -> WalkStep.Skip(WalkSkip.Excluded)
            led.info.type == FileType.Regular -> {
                WalkStep.File(led.info, viaLink = true, SeenFile(entry, linkPlace, landed, viaLink = true, ::mayReadAt))
            }
            !isFolder -> WalkStep.Skip(WalkSkip.NotFileOrFolder(led.info.type))
            !deferLinks -> folderStep(folder, checkNotNull(landed), viaLink = true)
            else -> WalkStep.LinkedFolder(folder)
        }
    }

    private fun staysIn(place: Path): Boolean = linksStayIn?.let { place.isAtOrBelow(it) } ?: true

    private fun mayReadAt(place: Path): Boolean = staysIn(place) && !rules.isExcluded(place)

    /** The symlink [entry] yielded as one, or what became of it when it could not be read. */
    private fun WalkFolder.linkItself(entry: Path): WalkStep {
        val target = try {
            linkTarget(entry)
        } catch (e: Exception) {
            if (e.saysNoLink()) return WalkStep.Skip(WalkSkip.Changed)
            val now = entry.afterFailedLinkRead(e, ::own)
            return if (now is Result.Error) now.error.failedLookupStep() else WalkStep.Skip(WalkSkip.Changed)
        }
        return WalkStep.Link(target)
    }

    /** Whether the walk enters [folder], found at [place], or why it does not. */
    private fun folderStep(
        folder: WalkEntry.Folder,
        place: Path,
        viaLink: Boolean,
    ): WalkStep {
        val walked = entered
        val at = place.inOneForm()
        if (walked != null && at in walked) return WalkStep.Skip(WalkSkip.AlreadyEntered(walked[at]))
        rules.refusal(folder, place)?.let { return WalkStep.Skip(it) }
        // Recorded only once entered, so a folder refused above is still walked under the next path that reaches it.
        walked?.put(at, folder.relative)
        return WalkStep.Folder(folder, place, viaLink)
    }
}

/** What the entries of one folder came to: the steps to yield, the folders to enter, and what `enter` threw. */
private class Looked(
    val yielded: List<Result<WalkEntry, WalkFailure>>,
    val subdirectories: List<Judged>,
    val thrown: Throwable?,
)

/**
 * A folder the walk judged it enters, seen at [place], waiting for its listing, [viaLink] when it is a link. It is
 * [reachedBy] what saw it.
 */
private class Judged(
    val entry: WalkEntry.Folder,
    val place: Path,
    val viaLink: Boolean,
    val reachedBy: WalkReach,
)

private fun WalkStep.Folder.judged(reachedBy: WalkReach): Judged = Judged(entry, place, viaLink, reachedBy)

/** A link to a folder, met in [folder], which was at [place] and is [reachedBy] what saw it there. */
private class PendingLink(
    val entry: WalkEntry.Folder,
    val folder: Path,
    val place: Path,
    val reachedBy: WalkReach,
)

/**
 * Whether this step is one a link to a folder can come to at its turn: passed over for what it leads to, or a failure
 * to read it. Anything else says it is no such link any more.
 */
private fun WalkStep.Yielded.isOfALinkToAFolder(): Boolean = when (this) {
    is WalkStep.Failed -> true
    is WalkStep.Skip -> when (why) {
        is WalkSkip.AlreadyEntered, WalkSkip.Excluded, WalkSkip.Refused, WalkSkip.LeadsOutside -> true
        else -> false
    }
    is WalkStep.File, is WalkStep.Link -> false
}

/** What the walk yields for this step at [path], [relative] below the root, a file read again through [reach]. */
private fun WalkStep.Yielded.yielded(
    path: Path,
    relative: Path,
    reach: WalkReach,
): Result<WalkEntry, WalkFailure> = when (this) {
    is WalkStep.File -> Ok(path.fileEntry(relative, info, viaLink).also { it.openSeen = { reach.openFile(seen) } })
    is WalkStep.Link -> Ok(WalkEntry.Link(path, relative, target))
    is WalkStep.Failed -> Err(WalkFailure(path, relative, error))
    is WalkStep.Skip -> Ok(WalkEntry.Skipped(path, relative, why))
}

/** The file at this path, [relative] below the root, as [info] read it, [viaLink] when a symlink led to it. */
private fun Path.fileEntry(
    relative: Path,
    info: FileInfo,
    viaLink: Boolean,
): WalkEntry.File = WalkEntry.File(this, relative, info.size, info.modifiedAt, viaLink)

private fun FileError.isLoop(): Boolean = this is FileError.Inaccessible && cause == SystemCause.Loop

/** What a walk does with one entry it listed. */
private sealed interface WalkStep {
    /** A step that enters no folder, yielded where the walk met it. */
    sealed interface Yielded : WalkStep

    class File(
        val info: FileInfo,
        val viaLink: Boolean,
        val seen: SeenFile,
    ) : Yielded

    data class Link(val target: Path) : Yielded

    /** A folder to enter, seen at [place], [viaLink] when it is a link. */
    class Folder(
        val entry: WalkEntry.Folder,
        val place: Path,
        val viaLink: Boolean,
    ) : WalkStep

    /** A link to a folder, which the walk takes once no real folder is left. */
    data class LinkedFolder(val entry: WalkEntry.Folder) : WalkStep

    data class Failed(val error: FileError) : Yielded

    data class Skip(val why: WalkSkip) : Yielded
}

/** What a walk does with an entry whose lookup failed with this: one nothing is at any more is [WalkSkip.Gone]. */
private fun FileError.failedLookupStep(): WalkStep =
    if (this is FileError.NotFound) WalkStep.Skip(WalkSkip.Gone) else WalkStep.Failed(this)

/** What a walk does with an entry still a symlink after the lookup of what it leads to failed with this. */
private fun FileError.LookupError.failedFollowStep(): WalkStep = when {
    // Its parent was just listed, so only the entry's own chain of links can go round.
    isLoop() -> WalkStep.Skip(WalkSkip.LinkLoop)
    // Still there as a link, so it is the link's target that is missing.
    this is FileError.NotFound -> WalkStep.Skip(WalkSkip.DanglingLink)
    else -> WalkStep.Failed(this)
}
