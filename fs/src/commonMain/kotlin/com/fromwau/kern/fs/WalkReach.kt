package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.path.entry
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.map

/** How a walk reaches its folders and files: held open where the platform can, else each by its path. */
internal interface WalkReach {
    /** The root, opened to be listed, every link on the way followed, or why its real path cannot be told. */
    fun root(): Result<WalkFolder, FileError>

    /** The folder the walk met as [folder] and saw at [place], opened to be listed, [viaLink] when it is a link. */
    fun open(
        folder: WalkEntry.Folder,
        place: Path,
        viaLink: Boolean,
    ): FolderOpening

    /** The folder [walked], seen at [place], opened again to look at one link in it. */
    fun openAgain(
        walked: Path,
        place: Path,
    ): FolderOpening

    /** The file the walk met as [file], opened for reading where it was seen. */
    fun openFile(file: SeenFile): Result<FileSource, FileError>
}

/**
 * A file the walk met as [path], an entry or, [viaLink], a link itself at [entryPlace], and saw at [place], null where
 * a link that may lead anywhere was followed without asking. [mayRead] judges a place as the walk judged this one.
 */
internal class SeenFile(
    val path: Path,
    val entryPlace: Path,
    val place: Path?,
    val viaLink: Boolean,
    val mayRead: (place: Path) -> Boolean,
) {
    /** The folder it was seen in: where the link led, or else the one it was walked in. */
    fun folder(): Path = (place.takeIf { viaLink } ?: path).folderOrDot()
}

/** What opening a folder the walk had judged came to. */
internal sealed interface FolderOpening {
    class Open(val folder: WalkFolder) : FolderOpening

    class Failed(val error: FileError) : FolderOpening

    /** It is not entered: [why] is [WalkSkip.Gone] or [WalkSkip.Changed]. */
    class Skipped(val why: WalkSkip) : FolderOpening
}

/** A folder the walk has reached at its real path [place], whose entries it looks at by the paths it walks them as. */
internal interface WalkFolder : AutoCloseable {
    val place: Path

    /**
     * How what was seen here last is reached: it opens the files and folders. Another one
     * may spell a place otherwise, so what was seen here is never handed to another.
     */
    val reachedBy: WalkReach

    fun list(): Result<List<Path>, FileError>

    /** What is at [entry] itself. */
    fun own(entry: Path): Result<FileInfo, FileError.LookupError>

    /** What the symlink [entry] holds, throwing why it cannot be read. */
    fun linkTarget(entry: Path): Path

    /** What the symlink [entry] leads to, its place told with [placeFiles] or where that is a folder. */
    fun follow(
        entry: Path,
        placeFiles: Boolean,
    ): Followed

    /** Whether [entry], seen as no link, may have been swapped for one before its place was told. */
    fun becameLink(entry: Path): Result<Boolean, FileError.LookupError>
}

/** What following a link came to. */
internal sealed interface Followed {
    /** It leads to [info] at [place], or to where no place could be told, for [unplaced]. */
    class Led(
        val info: FileInfo,
        val place: Path?,
        val unplaced: FileError.LookupError? = null,
    ) : Followed

    class Failed(val error: FileError.LookupError) : Followed

    /** Nothing is where it leads. */
    data object Dangling : Followed

    data object Changed : Followed
}

/** A root's entries as the call that made the walk listed them, and whether its folders can be [held] open. */
internal class RootListing(
    val entries: List<Path>,
    val held: Boolean,
)

/** Lists [root], held open where [lookups] can hold a folder so, as the walk then holds every other. */
internal fun listRoot(
    root: Path,
    lookups: WalkLookups,
): Result<RootListing, FileError> {
    val held = try {
        lookups.openFolder(root, followLast = true, toList = true)
    } catch (e: Exception) {
        return Err(root.rootFailure(e))
    }
    if (held != null) return held.entriesOf(root).map { RootListing(it, held = true) }
    val direct = lookups.list(root)
    val past = if (direct.isTooLong()) lookups.pastLimitFor(root) else null
    if (past != null) return listRoot(root, past).map { RootListing(it.entries, held = false) }
    return direct.map { RootListing(it, held = false) }
}

/** The entries of this folder, the root of a walk given as [root], which is then closed. */
private fun OpenFolder.entriesOf(root: Path): Result<List<Path>, FileError> = use {
    try {
        Ok(it.entriesAs(root))
    } catch (e: Exception) {
        Err(listFailed(root, e))
    }
}

/** This folder's entries in name order, by the paths they have when it is walked as [walked]. */
private fun OpenFolder.entriesAs(walked: Path): List<Path> = list().sorted().map { walked.entry(it) }

/** Why this root, a folder a moment ago, failed to open with [failure]. */
private fun Path.rootFailure(failure: Exception): FileError {
    if (failure.ioCause() != SystemCause.NotFound) return listFailed(this, failure)
    val now = metadata().getOrElse { return it }
    return if (now.type == FileType.Directory) listFailed(this, failure) else FileError.NotADirectory(this, typeOf(now))
}

/**
 * A walk that holds each folder open while it lists it and looks at its entries, and never goes by a path it walks. A
 * folder is let go of before anything is yielded, so one below it is opened again by its real path at its turn, through
 * no link.
 */
internal class HeldReach(
    private val root: Path,
    private val lookups: WalkLookups,
    private val excluded: LeftOut,
) : WalkReach {
    private val opener: FolderOpener = lookups::openFolder
    private var places = Places(opener)
    private val spelling = ListedSpelling(excluded)

    override fun root(): Result<WalkFolder, FileError> = try {
        val opened = opener(root, true, true) ?: error(NONE_HELD)
        val folder = opened.closedOnFailure {
            val real = places.of(opened) { lookups.realOrNull(root) }
            places = opener.placesFor(root, opened, real)
            val place = spelled(real).getOrElse { throw NameUntold(it) }
            places = places.withRootAt(place)
            spelling.knows(place)
            held(root, opened, place)
        }
        Ok(folder)
    } catch (e: NameUntold) {
        Err(e.error.about(root))
    } catch (e: Exception) {
        Err(root.rootFailure(lookups.plainFailure(e)))
    }

    override fun open(
        folder: WalkEntry.Folder,
        place: Path,
        viaLink: Boolean,
    ): FolderOpening = openAgain(folder.path, place)

    override fun openAgain(
        walked: Path,
        place: Path,
    ): FolderOpening = try {
        FolderOpening.Open(held(walked, places.open(place, toList = true), place))
    } catch (e: Exception) {
        when {
            e.meansReplaced() -> FolderOpening.Skipped(WalkSkip.Changed)
            e.ioCause() == SystemCause.NotFound -> FolderOpening.Skipped(WalkSkip.Gone)
            else -> FolderOpening.Failed(listFailed(walked, lookups.plainFailure(e)))
        }
    }

    /** [place], as the system names it now, by the names the excluded ones have, so none is reached by another. */
    fun spelled(place: Path): Result<Path, FileError.LookupError> {
        if (excluded.places.isEmpty()) return Ok(place)
        return spelling.of(place, FoldersHeld(lookups, places), AskedNames.BesideSpelled)
    }

    // A link's file is opened where the link was seen to lead, so one pointed elsewhere since is not followed there.
    override fun openFile(file: SeenFile): Result<FileSource, FileError> {
        val at = file.place ?: file.entryPlace
        val folder = try {
            places.open(at.folderOrDot(), toList = false)
        } catch (e: Exception) {
            if (e.meansReplaced()) return Err(FileError.FolderReplaced(lookups.plainPlace(file.folder())))
            return Err(file.path.lookupFailure(lookups.plainFailure(e)))
        }
        return try {
            val opened = folder.closedOnFailure {
                folder.openFile(at.nameOrEmpty(), followLast = file.place == null, about = file.path)
            }
            Ok(SourceInFolder(opened, folder))
        } catch (e: Exception) {
            Err(file.openFailure(e))
        }
    }

    private fun held(
        walked: Path,
        folder: OpenFolder,
        place: Path,
    ): WalkFolder = HeldWalkFolder(this, walked, folder, place, places, lookups)
}

/** Why opening this file, its folder reached, failed with [failure]. */
private fun SeenFile.openFailure(failure: Exception): FileError = when {
    failure is NotRegularFileFailure -> FileError.NotRegularFile(path, failure.type)
    // The open refuses a link at the name, and only one put there since the walk can be there.
    place != null && failure.ioCause() == SystemCause.Loop -> FileError.NotRegularFile(path, FileType.Symlink)
    else -> path.lookupFailure(failure)
}

/** Opens this file, the root of a walk, by its path, a link at its name followed only where the walk followed one. */
internal fun SeenFile.openAsRoot(lookups: WalkLookups): Result<FileSource, FileError> =
    openUnless(lookups) { becameLink(lookups) }

/** That this file, seen as no link, is one by now, or cannot be asked, or null while it is as it was seen. */
private fun SeenFile.becameLink(lookups: WalkLookups): FileError? {
    if (viaLink || !lookups.isLink(path).getOrElse { return it }) return null
    return FileError.NotRegularFile(path, FileType.Symlink)
}

/**
 * Opens this file by its path unless [moved] says why not. It is asked before the open and after it, so what is read is
 * what was there in between: on Windows the native and the Node.js open follow a link even where told not to.
 */
private fun SeenFile.openUnless(
    lookups: WalkLookups,
    moved: () -> FileError?,
): Result<FileSource, FileError> {
    moved()?.let { return Err(it) }
    val opened = try {
        lookups.openFile(path, followLinks = viaLink)
    } catch (e: Exception) {
        return Err(openFailure(e))
    }
    val since = moved() ?: return Ok(opened)
    opened.closeQuietly()
    return Err(since)
}

/** The open file [file], with the [folder] it was opened in, held for as long. */
internal class SourceInFolder(
    private val file: FileSource,
    private val folder: OpenFolder,
) : FileSource by file {
    override fun close() = folder.use { file.close() }
}

/** The folder [folder], walked as [walked] and found at [place], every entry looked up in it by one name. */
private class HeldWalkFolder(
    override val reachedBy: HeldReach,
    private val walked: Path,
    private val folder: OpenFolder,
    override val place: Path,
    private val places: Places,
    private val lookups: WalkLookups,
) : WalkFolder {
    override fun list(): Result<List<Path>, FileError> = try {
        Ok(folder.entriesAs(walked))
    } catch (e: Exception) {
        Err(listFailed(walked, lookups.plainFailure(e)))
    }

    override fun own(entry: Path): Result<FileInfo, FileError.LookupError> {
        // It could be looked up here, but a caller could do nothing with a path the system takes nowhere.
        if (entry.encodedBytes().size >= PATH_MAX_BYTES) {
            return Err(FileError.Inaccessible(entry, SystemCause.NameTooLong, null))
        }
        entry.refusedPath()?.let { return it }
        return try {
            Ok(folder.statusOf(entry.nameOrEmpty()).info)
        } catch (e: Exception) {
            Err(entry.lookupFailure(lookups.plainFailure(e)))
        }
    }

    override fun linkTarget(entry: Path): Path = Path(folder.readLink(entry.nameOrEmpty()))

    override fun follow(
        entry: Path,
        placeFiles: Boolean,
    ): Followed = try {
        val led = folder.follow(entry.nameOrEmpty(), place, placeFiles, places) { lookups.realOrNull(entry) }
        val nameless = if (led.place == null) FileError.Inaccessible(entry, SystemCause.NotFound, null) else null
        val place = led.place?.let { reachedBy.spelled(it).getOrElse { e -> return Followed.Failed(e.about(entry)) } }
        Followed.Led(led.info, place, nameless)
    } catch (e: Exception) {
        val now = own(entry)
        when {
            // What failed may be reading it as a link, which it no longer is, or was not for a moment.
            e.saysNoLink() || e is FolderMoved -> Followed.Changed
            now is Result.Success && now.value.type != FileType.Symlink -> Followed.Changed
            now is Result.Error && now.error is FileError.NotFound -> Followed.Changed
            e.ioCause() == SystemCause.NotFound -> Followed.Dangling
            else -> Followed.Failed(entry.lookupFailure(lookups.plainFailure(e)))
        }
    }

    // Its place is the name it was seen at in this folder, which no swap since changes.
    override fun becameLink(entry: Path): Result<Boolean, FileError.LookupError> = Ok(false)

    override fun close() = folder.close()
}

internal fun Path.lookupFailure(failure: Exception): FileError.LookupError =
    if (failure.ioCause() == SystemCause.NotFound) FileError.NotFound(this) else inaccessible(this, failure)

/**
 * A walk where no folder can be held: each is reached by its path, and asked before and after its listing whether it is
 * still where it was seen. A swap undone between two of those questions goes unnoticed. With something [excluded], the
 * place of a file a link leads to is always asked for as its folder lists it, at one more lookup for each such link,
 * and otherwise only where it is told and looks to be outside the root.
 */
internal class PathReach(
    private val root: Path,
    private val lookups: WalkLookups,
    private val excluded: LeftOut,
) : WalkReach {
    /** Whether the system names real paths here at all, as some Windows volumes do not. */
    private var namesPlaces = true
    private var rootPlace = root
    private val folders = FoldersByPath(lookups)
    private val spelling = ListedSpelling(excluded)

    override fun root(): Result<WalkFolder, FileError> {
        // Nothing below a root whose place was not told could be told to be still below it, or to be excluded.
        val real = try {
            lookups.realOrUntold(root)
        } catch (e: NameUntold) {
            return Err(e.error)
        }
        namesPlaces = real != null
        rootPlace = spelled(real ?: root, AskedNames.BesideSpelled).getOrElse { return Err(it.about(root)) }
        spelling.knows(rootPlace)
        return Ok(folder(rootPlace) { lookups.list(root) })
    }

    override fun open(
        folder: WalkEntry.Folder,
        place: Path,
        viaLink: Boolean,
    ): FolderOpening {
        // Asked before the listing too, so a link put in its place is never opened, and after it, so one put there
        // while it was listed is never listed through.
        movedFrom(folder.path, place, viaLink)?.let { return it }
        val listed = lookups.list(folder.path)
        movedFrom(folder.path, place, viaLink)?.let { return it }
        return FolderOpening.Open(folder(place) { listed })
    }

    override fun openAgain(
        walked: Path,
        place: Path,
    ): FolderOpening = FolderOpening.Open(folder(place) { lookups.list(walked) })

    /** The real path [place] as this walk spells it, the rest as [ListedSpelling.of] takes it. */
    fun spelled(
        place: Path,
        asks: AskedNames = AskedNames.Every,
        known: Path? = null,
        failsUntold: Boolean = false,
    ): Result<Path, FileError.LookupError> =
        if (lookups.tellsListedNames) Ok(place) else spelling.of(place, folders, asks, known, failsUntold)

    override fun openFile(file: SeenFile): Result<FileSource, FileError> =
        file.openUnless(lookups) { file.movedError() }

    /** Why this file is not read any more, or null while it is where the walk may read it. */
    private fun SeenFile.movedError(): FileError? {
        becameLink(lookups)?.let { return it }
        if (!namesPlaces) return null
        val now = lookups.realPath(path).getOrElse { return it }
        val still = if (viaLink) {
            spelled(now, AskedNames.ButTheLast).map(mayRead)
        } else {
            now.isStill(checkNotNull(place), AskedNames.ButTheLast)
        }
        return if (still.getOrElse { return it.about(path) }) null else FileError.FolderReplaced(folder())
    }

    /** Why the folder at [path] is not the one seen at [place] any more, or null while it is. */
    private fun movedFrom(
        path: Path,
        place: Path,
        viaLink: Boolean,
    ): FolderOpening? {
        if (namesPlaces) {
            val now = lookups.realOrNull(path) ?: lookups.realPath(path).getOrElse {
                return if (it is FileError.NotFound) FolderOpening.Skipped(WalkSkip.Gone) else FolderOpening.Failed(it)
            }
            val still = now.isStill(place).getOrElse { return FolderOpening.Failed(it.about(path)) }
            if (!still) return FolderOpening.Skipped(WalkSkip.Changed)
        }
        if (viaLink || !lookups.isLink(path).getOrElse { return FolderOpening.Failed(it) }) return null
        return FolderOpening.Skipped(WalkSkip.Changed)
    }

    /** Whether this real path, asked for now, is [place], as this walk spells it, or why that cannot be told. */
    private fun Path.isStill(
        place: Path,
        asks: AskedNames = AskedNames.Every,
    ): Result<Boolean, FileError.LookupError> {
        if (inOneForm() == place.inOneForm()) return Ok(true)
        // Spelled as asked for where a lookup failed, it would look like another place.
        return spelled(this, asks, known = place, failsUntold = true)
            .map { it.inOneForm() == place.inOneForm() }
    }

    private fun folder(
        place: Path,
        listing: () -> Result<List<Path>, FileError>,
    ): WalkFolder =
        PathWalkFolder(this, lookups, place, root, rootPlace, namesPlaces, excluded.places.isNotEmpty(), listing)
}

/** The folder at [place], its entries looked at by their paths, the rest as [PathReach] has it. */
private class PathWalkFolder(
    override val reachedBy: PathReach,
    private val lookups: WalkLookups,
    override val place: Path,
    root: Path,
    private val rootPlace: Path,
    private val namesPlaces: Boolean,
    private val hasExcluded: Boolean,
    private val listing: () -> Result<List<Path>, FileError>,
) : WalkFolder {
    private val real = RealFolder(place.namedAs(root))

    override fun list(): Result<List<Path>, FileError> = listing()

    override fun own(entry: Path): Result<FileInfo, FileError.LookupError> = lookups.ownInfo(entry)

    override fun linkTarget(entry: Path): Path = lookups.linkTarget(entry)

    override fun follow(
        entry: Path,
        placeFiles: Boolean,
    ): Followed {
        // Worked out from the folder's real path, since resolving every folder from the root again is most of the cost.
        val resolved = if (namesPlaces) lookups.resolvedFrom(real, entry) else null
        // A link may spell what it leads to in another case, which only the system can put right.
        val asks = resolved?.let { asksSpelling(it.path, it.info, placeFiles) }
        val spelled = try {
            resolved?.takeIf { asks == true }?.let { lookups.realOrUnless(it.path, ::leavesUntold) }
        } catch (e: NameUntold) {
            return Followed.Failed(e.error.about(entry))
        }
        val target = spelled ?: resolved?.path ?: lookups.realOrNull(entry)
        val led = resolved?.let { Ok(it.info) } ?: lookups.info(target ?: entry)
        // A link both before and after the lookup of what it leads to, or else what was read may be a file put there.
        if (!lookups.isLink(entry).getOrElse { return Followed.Failed(it) }) return Followed.Changed
        val info = when (led) {
            is Result.Success -> led.value
            is Result.Error if led.error is FileError.NotFound -> return Followed.Dangling
            is Result.Error -> return Followed.Failed(led.error)
        }
        // resolvedFrom refuses a target ending in a slash at a file; Darwin's stat follows it there, against POSIX.
        if (resolved == null && info.type != FileType.Directory && entry.targetEndsInSeparator()) {
            return Followed.Dangling
        }
        if (target != null) {
            if (!(asks ?: asksSpelling(target, info, placeFiles))) return Followed.Led(info, target)
            val names = if (info.type == FileType.Directory) AskedNames.Every else AskedNames.ButTheLast
            val listed = reachedBy.spelled(target, names, known = place)
                .getOrElse { return Followed.Failed(it.about(entry)) }
            return Followed.Led(info, listed)
        }
        return when (val real = lookups.realPath(entry)) {
            is Result.Success -> Followed.Changed
            // Its target was looked up just now, so what is there has no name.
            is Result.Error if real.error is FileError.NotFound ->
                Followed.Led(info, place = null, FileError.Inaccessible(entry, SystemCause.NotFound, null))
            is Result.Error -> Followed.Led(info, place = null, real.error)
        }
    }

    /** Whether a link is not followed for [failure] to tell the real path of what it leads to, which is there. */
    private fun leavesUntold(failure: FileError.LookupError): Boolean =
        // The root has a real path, so where this may be an excluded one, it is no sign that places have none here.
        if (hasExcluded) failure !is FileError.NotFound else failure.leavesPlaceUntold()

    private fun asksSpelling(
        path: Path,
        info: FileInfo,
        placeFiles: Boolean,
    ): Boolean = hasExcluded || info.type == FileType.Directory || placeFiles && !path.isAtOrBelow(rootPlace)

    override fun becameLink(entry: Path): Result<Boolean, FileError.LookupError> = lookups.isLink(entry)

    override fun close() = Unit
}

/** Whether the symlink here holds a target ending in a separator, which only a folder answers; false if unread. */
private fun Path.targetEndsInSeparator(): Boolean = try {
    readLinkTarget(this).endsInSeparator()
} catch (_: Exception) {
    false
}

/** How the folders of a walk are asked for names, its root being at [rootPlace], or null where that is not told. */
internal class FoldersFrom(
    val folders: FoldersAsked,
    val rootPlace: Path?,
)

/** How the folders of a walk of [root] are asked for names: held open where they can be. */
internal fun WalkLookups.foldersFrom(root: Path): FoldersFrom {
    val opener: FolderOpener = ::openFolder
    val opened = try {
        opener(root, true, false)
    } catch (e: Exception) {
        val failed = root.lookupFailure(plainFailure(e))
        if (!failed.isLasting()) throw NameUntold(failed)
        // The walk cannot begin there either.
        return FoldersFrom(FoldersHeld(this, Places(opener)), rootPlace = null)
    }
    if (opened == null) return FoldersFrom(FoldersByPath(this), realOrUntold(root) ?: root)
    return try {
        opened.use {
            val place = Places(opener).of(it) { realOrNull(root) }
            FoldersFrom(FoldersHeld(this, opener.placesFor(root, it, place)), place)
        }
    } catch (e: Exception) {
        throw NameUntold(root.lookupFailure(plainFailure(e)))
    }
}

/** A real path, and the part of it, [bySystem], whose names are the system's own, not the ones it was asked by. */
private class PlaceFound(
    val place: Path,
    val bySystem: Path,
)

/**
 * The real path of [path] as [spelling] has it, each folder on the way asked as [folders] does. It is told as a walk
 * tells the places of what it meets, so of one the system cannot name too where folders can be held.
 */
internal fun WalkLookups.placeOf(
    path: Path,
    spelling: ListedSpelling,
    folders: () -> FoldersAsked,
): Result<Path, FileError.LookupError> {
    // Refused first, since a system may fail otherwise on a path holding a NUL.
    path.refusedPath()?.let { return it }
    val held = try {
        placeByFolders(path)
    } catch (e: Exception) {
        val failed = if (e is NameUntold) e.error.about(path) else path.lookupFailure(plainFailure(e))
        if (!failed.isLasting() || realPath(path).isTooLong()) return Err(failed)
        null
    }
    val found = held ?: realPath(path).getOrElse { return Err(it) }.let { PlaceFound(it, bySystem = it) }
    if (tellsListedNames) {
        spelling.knows(found.bySystem)
        if (found.bySystem == found.place) return Ok(found.place)
    }
    return try {
        spelling.of(found.place, folders())
    } catch (e: NameUntold) {
        Err(e.error)
    }
}

private fun WalkLookups.placeByFolders(path: Path): PlaceFound? {
    val opener: FolderOpener = ::openFolder
    val places = Places(opener)
    val resolved = { realOrUntold(path) }
    val folder = try {
        opener(path, true, false) ?: return null
    } catch (e: Exception) {
        if (e.ioCause() != SystemCause.NotFound) throw e
        null
    }
    if (folder != null) return folder.use { places.of(it, resolved) }.let { PlaceFound(it, bySystem = it) }
    return opener(path.folderOrDot(), true, false)?.use { above ->
        val name = path.nameOrEmpty()
        val place = places.of(above) { realOrUntold(path.folderOrDot()) }
        val isLink = above.statusOf(name).info.type == FileType.Symlink
        val at = if (isLink) above.follow(name, place, placeFiles = true, places, resolved).place else place.entry(name)
        at?.let { PlaceFound(it, bySystem = it.folderOrDot()) }
    }
}

internal fun Result<*, FileError>.isTooLong(): Boolean = this is Result.Error && error.isTooLong()

internal fun FileError.isTooLong(): Boolean = this is FileError.Inaccessible && cause == SystemCause.NameTooLong
