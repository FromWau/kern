package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.path.entry
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.map

/** How a walk reaches its folders: held open where the platform can, else each by its path. */
internal interface WalkReach {
    /** The root, opened to be listed, every link on the way followed, or why its real path cannot be told. */
    fun root(): Result<WalkFolder, FileError>

    /** The folder the walk met as [folder] and saw at [spot], opened to be listed, [viaLink] when it is a link. */
    fun open(
        folder: WalkEntry.Folder,
        spot: WalkSpot,
        viaLink: Boolean,
    ): FolderOpening

    /** The folder [walked], seen at [spot], opened again to look at one link in it. */
    fun openAgain(
        walked: Path,
        spot: WalkSpot,
    ): FolderOpening
}

/** Where the walk saw something: its real path [place], and what tells it apart, [seen], where folders are held. */
internal class WalkSpot(
    val place: Path,
    val seen: Seen? = null,
)

/** What opening a folder the walk had judged came to. */
internal sealed interface FolderOpening {
    class Open(val folder: WalkFolder) : FolderOpening

    class Failed(val error: FileError) : FolderOpening

    /** It is not entered: [why] is [WalkSkip.Gone] or [WalkSkip.Changed]. */
    class Skipped(val why: WalkSkip) : FolderOpening
}

/** A folder the walk has reached, whose entries it lists and looks at by the paths it walks them as. */
internal interface WalkFolder : AutoCloseable {
    val spot: WalkSpot

    fun list(): Result<List<Path>, FileError>

    /** What is at [entry] itself. */
    fun own(entry: Path): Result<OwnLook, FileError.LookupError>

    /** What the symlink [entry] holds, throwing why it cannot be read. */
    fun linkTarget(entry: Path): Path

    /** What the symlink [entry] leads to, its place told with [placeFiles] or where that is a folder. */
    fun follow(
        entry: Path,
        placeFiles: Boolean,
    ): Followed

    /** Whether [entry], seen as no link, may have been swapped for one before its place was told. */
    fun becameLink(entry: Path): Boolean
}

/** What an entry is itself, and where the walk saw it. */
internal class OwnLook(
    val info: FileInfo,
    val spot: WalkSpot,
)

/** What following a link came to. */
internal sealed interface Followed {
    /** It leads to [info] at [spot], or to where no place could be told, for [unplaced]. */
    class Led(
        val info: FileInfo,
        val spot: WalkSpot?,
        val unplaced: FileError.LookupError? = null,
    ) : Followed

    class Failed(val error: FileError.LookupError) : Followed

    /** Nothing is where it leads. */
    data object Dangling : Followed

    data object Changed : Followed
}

/** A root's entries as one call listed them, and what told the root apart then, null where folders are not held. */
internal class RootListing(
    val entries: List<Path>,
    val key: FileKey?,
)

/** How a walk reaches its folders, and its root as listed when that was found out. */
internal class ReachedRoot(
    val reach: WalkReach,
    val listing: RootListing,
)

/** Lists [root], held open where [lookups] can hold a folder so, as the walk then holds every other. */
internal fun reachRoot(
    root: Path,
    lookups: WalkLookups,
): Result<ReachedRoot, FileError> {
    val held = try {
        lookups.openFolder(root, followLast = true, toList = true)
    } catch (e: Exception) {
        return Err(root.rootFailure(e))
    }
    if (held == null) return lookups.list(root).map { ReachedRoot(PathReach(root, lookups), RootListing(it, null)) }
    return held.use {
        try {
            val listing = RootListing(it.entriesAs(root), it.status().key)
            Ok(ReachedRoot(HeldReach(root, lookups::openFolder), listing))
        } catch (e: Exception) {
            Err(listFailed(root, e))
        }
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
 * no link, and has to be the folder that was seen there.
 */
private class HeldReach(
    private val root: Path,
    private val opener: FolderOpener,
) : WalkReach {
    override fun root(): Result<WalkFolder, FileError> = try {
        val opened = opener(root, true, true) ?: error(NONE_HELD)
        Ok(opened.closedOnFailure { held(root, opened, Seen(opened.place(opener), opened.status().key, above = null)) })
    } catch (e: Exception) {
        Err(root.rootFailure(e))
    }

    override fun open(
        folder: WalkEntry.Folder,
        spot: WalkSpot,
        viaLink: Boolean,
    ): FolderOpening = openAgain(folder.path, spot)

    override fun openAgain(
        walked: Path,
        spot: WalkSpot,
    ): FolderOpening {
        val seen = checkNotNull(spot.seen)
        return try {
            FolderOpening.Open(held(walked, opener.openAgain(seen, toList = true), seen))
        } catch (e: Exception) {
            when {
                e.meansReplaced() -> FolderOpening.Skipped(WalkSkip.Changed)
                e.ioCause() == SystemCause.NotFound -> FolderOpening.Skipped(WalkSkip.Gone)
                else -> FolderOpening.Failed(listFailed(walked, e))
            }
        }
    }

    private fun held(
        walked: Path,
        folder: OpenFolder,
        seen: Seen,
    ): WalkFolder = HeldWalkFolder(walked, folder, seen, opener)
}

/** The folder [folder], walked as [walked] and found at [seen], every entry looked up in it by one name. */
private class HeldWalkFolder(
    private val walked: Path,
    private val folder: OpenFolder,
    private val seen: Seen,
    private val opener: FolderOpener,
) : WalkFolder {
    override val spot = WalkSpot(seen.place, seen)

    override fun list(): Result<List<Path>, FileError> = try {
        Ok(folder.entriesAs(walked))
    } catch (e: Exception) {
        Err(listFailed(walked, e))
    }

    override fun own(entry: Path): Result<OwnLook, FileError.LookupError> {
        // It could be looked up here, but a caller could do nothing with a path the system takes nowhere.
        if (entry.encodedBytes().size >= PATH_MAX_BYTES) {
            return Err(FileError.Inaccessible(entry, SystemCause.NameTooLong, null))
        }
        entry.refusedPath()?.let { return it }
        return try {
            val status = folder.statusOf(entry.nameOrEmpty())
            val place = seen.place.entry(entry.nameOrEmpty())
            Ok(OwnLook(status.info, WalkSpot(place, Seen(place, status.key, seen.key))))
        } catch (e: Exception) {
            Err(entry.lookupFailure(e))
        }
    }

    override fun linkTarget(entry: Path): Path = Path(folder.readLink(entry.nameOrEmpty()))

    override fun follow(
        entry: Path,
        placeFiles: Boolean,
    ): Followed = try {
        val landing = folder.follow(entry.nameOrEmpty(), seen.place, placeFiles, opener)
        val spot = landing.seen?.let { WalkSpot(it.place, it) }
        val nameless = if (spot == null) FileError.Inaccessible(entry, SystemCause.NotFound, null) else null
        Followed.Led(landing.info, spot, nameless)
    } catch (e: Exception) {
        val now = own(entry)
        when {
            // What failed may be reading it as a link, which it no longer is.
            now is Result.Success && now.value.info.type != FileType.Symlink -> Followed.Changed
            now is Result.Error && now.error is FileError.NotFound -> Followed.Changed
            e is FolderMoved -> Followed.Changed
            e.ioCause() == SystemCause.NotFound -> Followed.Dangling
            else -> Followed.Failed(entry.lookupFailure(e))
        }
    }

    // Its place is the name it was seen at in this folder, which no swap since changes.
    override fun becameLink(entry: Path): Boolean = false

    override fun close() = folder.close()
}

private fun Path.lookupFailure(failure: Exception): FileError.LookupError =
    if (failure.ioCause() == SystemCause.NotFound) FileError.NotFound(this) else inaccessible(this, failure)

/**
 * A walk where no folder can be held: each is reached by its path, and asked before and after its listing whether it is
 * still where it was seen. A swap undone between two of those questions goes unnoticed.
 */
private class PathReach(
    private val root: Path,
    private val lookups: WalkLookups,
) : WalkReach {
    /** Whether the system names real paths here at all, as some Windows volumes do not. */
    private var namesPlaces = true

    override fun root(): Result<WalkFolder, FileError> {
        val real = lookups.realOrNull(root)
        // Nothing below a root past the limit could be told to be still below it.
        if (real == null) lookups.tooLongToName(root)?.let { return Err(it) }
        namesPlaces = real != null
        return Ok(folder(WalkSpot(real ?: root)) { lookups.list(root) })
    }

    override fun open(
        folder: WalkEntry.Folder,
        spot: WalkSpot,
        viaLink: Boolean,
    ): FolderOpening {
        // Asked before the listing too, so a link put in its place is never opened, and after it, so one put there
        // while it was listed is never listed through.
        movedFrom(folder.path, spot.place, viaLink)?.let { return it }
        val listed = lookups.list(folder.path)
        movedFrom(folder.path, spot.place, viaLink)?.let { return it }
        return FolderOpening.Open(folder(spot) { listed })
    }

    override fun openAgain(
        walked: Path,
        spot: WalkSpot,
    ): FolderOpening = FolderOpening.Open(folder(spot) { lookups.list(walked) })

    /** Why the folder at [path] is not the one seen at [place] any more, or null while it is. */
    private fun movedFrom(
        path: Path,
        place: Path,
        viaLink: Boolean,
    ): FolderOpening? {
        val now = lookups.realOrNull(path) ?: path.takeIf { !namesPlaces }
        if (now == null) {
            return when (val real = lookups.realPath(path)) {
                is Result.Error if real.error !is FileError.NotFound -> FolderOpening.Failed(real.error)
                is Result.Error -> FolderOpening.Skipped(WalkSkip.Gone)
                is Result.Success -> FolderOpening.Skipped(WalkSkip.Changed)
            }
        }
        val still = (now == place || !namesPlaces) && (viaLink || !lookups.isLink(path))
        return if (still) null else FolderOpening.Skipped(WalkSkip.Changed)
    }

    private fun folder(
        spot: WalkSpot,
        listing: () -> Result<List<Path>, FileError>,
    ): WalkFolder = PathWalkFolder(lookups, spot, namesPlaces, listing)
}

/** The folder at [spot], its entries looked at by their paths; [namesPlaces] as [PathReach] has it. */
private class PathWalkFolder(
    private val lookups: WalkLookups,
    override val spot: WalkSpot,
    private val namesPlaces: Boolean,
    private val listing: () -> Result<List<Path>, FileError>,
) : WalkFolder {
    private val real = RealFolder(spot.place)

    override fun list(): Result<List<Path>, FileError> = listing()

    override fun own(entry: Path): Result<OwnLook, FileError.LookupError> =
        when (val looked = lookups.ownInfo(entry)) {
            is Result.Success -> Ok(OwnLook(looked.value, WalkSpot(spot.place.entry(entry.nameOrEmpty()))))
            is Result.Error -> looked
        }

    override fun linkTarget(entry: Path): Path = lookups.linkTarget(entry)

    override fun follow(
        entry: Path,
        placeFiles: Boolean,
    ): Followed {
        // Worked out from the folder's real path, since resolving every folder from the root again is most of the cost.
        val resolved = if (namesPlaces) lookups.resolvedFrom(real, entry) else null
        val place = resolved?.path ?: lookups.realOrNull(entry)
        val led = resolved?.let { Ok(it.info) } ?: lookups.info(place ?: entry)
        // A link both before and after the lookup of what it leads to, or else what was read may be a file put there.
        if (!lookups.isLink(entry)) return Followed.Changed
        val info = when (led) {
            is Result.Success -> led.value
            is Result.Error if led.error is FileError.NotFound -> return Followed.Dangling
            is Result.Error -> return Followed.Failed(led.error)
        }
        // resolvedFrom refuses a target ending in a slash at a file; Darwin's stat follows it there, against POSIX.
        if (resolved == null && info.type != FileType.Directory && entry.targetEndsInSeparator()) {
            return Followed.Dangling
        }
        if (place != null) return Followed.Led(info, WalkSpot(place))
        return when (val real = lookups.realPath(entry)) {
            is Result.Success -> Followed.Changed
            // Its target was looked up just now, so what is there has no name.
            is Result.Error if real.error is FileError.NotFound ->
                Followed.Led(info, spot = null, FileError.Inaccessible(entry, SystemCause.NotFound, null))
            is Result.Error -> Followed.Led(info, spot = null, real.error)
        }
    }

    override fun becameLink(entry: Path): Boolean = lookups.isLink(entry)

    override fun close() = Unit
}

/** Whether the symlink here holds a target ending in a separator, which only a folder answers; false if unread. */
private fun Path.targetEndsInSeparator(): Boolean = try {
    readLinkTarget(this).endsInSeparator()
} catch (_: Exception) {
    false
}

/** Why the system names no real path for [path], when that is its length; null for any other reason, or for none. */
private fun WalkLookups.tooLongToName(path: Path): FileError.LookupError? = when (val real = realPath(path)) {
    is Result.Success -> null
    is Result.Error -> real.error.takeIf { it.isTooLong() }
}

/**
 * The real path of [path], told as this walk tells the places of what it meets, so the two compare equal; one past the
 * system's limit too where folders can be held.
 */
internal fun WalkLookups.placeOf(path: Path): Result<Path, FileError.LookupError> {
    val real = realPath(path)
    val tooLong = real is Result.Error && real.error.isTooLong()
    if (real is Result.Error && !tooLong) return real
    return try {
        placeByFolders(path)?.let { Ok(it) } ?: real
    } catch (e: Exception) {
        if (tooLong) Err(path.lookupFailure(e)) else real
    }
}

private fun WalkLookups.placeByFolders(path: Path): Path? {
    val opener: FolderOpener = ::openFolder
    val folder = try {
        opener(path, true, false) ?: return null
    } catch (e: Exception) {
        if (e.ioCause() != SystemCause.NotFound) throw e
        null
    }
    if (folder != null) return folder.use { it.place(opener) }
    return opener(path.folderOrDot(), true, false)?.use { above ->
        val name = path.nameOrEmpty()
        val place = above.place(opener)
        val isLink = above.statusOf(name).info.type == FileType.Symlink
        if (isLink) above.follow(name, place, placeFiles = true, opener).seen?.place else place.entry(name)
    }
}

private fun FileError.isTooLong(): Boolean = this is FileError.Inaccessible && cause == SystemCause.NameTooLong
