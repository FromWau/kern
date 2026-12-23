package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.path.entry
import com.fromwau.kern.result.getOrNull

/** How a walk opens a folder, as [openFolder] does; a test can stand between. */
internal typealias FolderOpener = (path: Path, followLast: Boolean, toList: Boolean) -> OpenFolder?

/**
 * Tells where the folders a walk holds are, their places, and opens them again there. A place is a real path, and is
 * opened through no link, so the folder there is the one of that name now, whatever a link put meanwhile leads to.
 */
internal open class Places(protected val opener: FolderOpener) {
    /** The folder at [place], reached through no link at any name, or [FolderMoved] where that cannot be told. */
    open fun open(
        place: Path,
        toList: Boolean,
    ): OpenFolder = opener.openAt(place, toList)

    /**
     * The real path of [folder], asked of the open folder itself. Where the system names none, as past its limit on a
     * path, it is put together from the names the folders above have for it. Where one of those may only be searched,
     * [resolved], where the system says the folder is, is taken once it leads back to it.
     */
    open fun of(
        folder: OpenFolder,
        resolved: () -> Path? = { null },
    ): Path {
        folder.placeOrNull()?.let { return it }
        val place = try {
            folder.placeByFoldersAbove()
        } catch (e: Exception) {
            if (e.ioCause() != SystemCause.Denied) throw e
            return resolved()?.takeIf { leadsTo(it, folder) } ?: throw e
        }
        // A folder above may have moved while the names were read, so they count only where they lead back here.
        val there = opener.openAt(place, toList = false).use { it.status().key }
        if (there != folder.status().key) throw FolderMoved(place)
        return place
    }

    /** These places where the walk spells the one of its root as [place]. */
    open fun withRootAt(place: Path): Places = this

    /** Whether [folder] is what is at [place]. Both are open while they are compared, so its number stays its own. */
    fun leadsTo(
        place: Path,
        folder: OpenFolder,
    ): Boolean = try {
        opener.openAt(place, toList = false).use { it.status().key } == folder.status().key
    } catch (e: Exception) {
        if (e.ioCause() == SystemCause.TooManyOpenFiles) throw e
        false
    }
}

/**
 * The [Places] of a walk whose root is at [rootPlace] but cannot be reached there: one in another mount namespace, as
 * below `/proc/<pid>/root`, or below a folder this user may not search. It is opened as [root], as the caller gave it,
 * and what is below it from there. The system may tell the root's place by another spelling, [systemPlace].
 */
private class PlacesBelowRoot(
    opener: FolderOpener,
    private val root: Path,
    private val rootPlace: Path,
    private val systemPlace: Path = rootPlace,
) : Places(opener) {
    /** Places outside the root where a link led and this process finds something else, or nothing. */
    private val unreachable = mutableSetOf<Path>()

    override fun withRootAt(place: Path): Places = PlacesBelowRoot(opener, root, rootPlace = place, systemPlace)

    override fun open(
        place: Path,
        toList: Boolean,
    ): OpenFolder {
        val top = listOf(rootPlace, systemPlace).firstOrNull { place.startsWith(it) }
        if (top == null) {
            if (unreachable.any { place.startsWith(it) }) {
                throw OsCallFailure(SystemCause.Other, place, "this path leads to something else here")
            }
            return opener.openAt(place, toList)
        }
        val names = place.steps().drop(top.steps().size)
        val opened = opener(root, true, toList && names.isEmpty()) ?: error(NONE_HELD)
        val now = opened.closedOnFailure { opened.placeOrNull() }
        if (now != null && now != systemPlace) {
            opened.close()
            throw FolderMoved(root)
        }
        return opened.descend(names, toList)
    }

    override fun of(
        folder: OpenFolder,
        resolved: () -> Path?,
    ): Path {
        val place = super.of(folder, resolved)
        // The same path can be another folder's here, so it counts only where it leads back.
        if (!place.startsWith(systemPlace)) {
            if (!leadsTo(place, folder)) unreachable += place
        } else if (open(place, toList = false).use { it.status().key } != folder.status().key) {
            throw FolderMoved(place)
        }
        return place
    }
}

/** The [Places] of a walk whose root, given as [root], is held as [opened] and at [rootPlace]. */
internal fun FolderOpener.placesFor(
    root: Path,
    opened: OpenFolder,
    rootPlace: Path,
): Places {
    val places = Places(this)
    return if (places.leadsTo(rootPlace, opened)) places else PlacesBelowRoot(this, root, rootPlace)
}

private fun OpenFolder.placeByFoldersAbove(): Path {
    val names = ArrayDeque<OsString>()
    var folder = this
    try {
        while (true) {
            val above = folder.open(Path(PARENT_DIR), followLast = true, toList = true)
            val below = folder
            folder = above
            try {
                // Below stays open until its name is found, since its number may be another once it is let go.
                val key = below.status().key
                if (above.status().key == key) return Path("/").withNames(names)
                val name = above.list().firstOrNull { above.keyOrNull(it) == key }
                names.addFirst(name ?: throw FolderMoved(Path(CURRENT_DIR)))
            } finally {
                if (below !== this) below.close()
            }
            above.placeOrNull()?.let { return it.withNames(names) }
        }
    } finally {
        if (folder !== this) folder.close()
    }
}

internal fun OpenFolder.keyOrNull(name: OsString): FileKey? = try {
    statusOf(name).key.takeIf { it.tellsFiles() }
} catch (e: Exception) {
    if (e.ioCause() == SystemCause.NotFound) null else throw e
}

/**
 * [place] as a caller knows it: without [WalkLookups.secondRoot], where the folders on the way are the same ones there.
 * What is at [place] may be gone or a link by now, so the last folder that can be told decides.
 */
internal fun WalkLookups.plainPlace(place: Path): Path {
    val second = secondRoot?.takeIf { place.startsWith(it) } ?: return place
    val names = place.steps().drop(second.steps().size)
    val first = place.root()
    for (count in names.size downTo 1) {
        val way = names.take(count)
        val key = ownKeyIfTold(second.withNames(way)) ?: continue
        return if (ownKeyIfTold(first.withNames(way)) == key) first.withNames(names) else place
    }
    return place
}

// It only chooses how a path is shown, so a lookup that failed is no failure of its own.
private fun WalkLookups.ownKeyIfTold(path: Path): FileKey? = ownKey(path).getOrNull()?.takeIf { it.tellsFiles() }

/** This [failure] naming its [plainPlace], since an error shows it to the caller. */
internal fun WalkLookups.plainFailure(failure: Exception): Exception {
    if (failure is FolderMoved) return FolderMoved(plainPlace(failure.place))
    if (failure !is OsCallFailure) return failure
    val plain = plainPlace(failure.path)
    if (plain == failure.path) return failure
    return OsCallFailure(failure.ioCause, plain, failure.words, failure.errno, failure.cause)
}

private fun Path.withNames(names: List<OsString>): Path = names.fold(this) { path, name -> path.entry(name) }

/**
 * The folder at the real path [place], reached through no link at any name. It is opened by its path and asked where it
 * is; where that is not [place], or cannot be told, it is opened again a name at a time, each in the folder before it.
 */
internal fun FolderOpener.openAt(
    place: Path,
    toList: Boolean,
): OpenFolder {
    val names = place.steps()
    var known = names.size
    var bytes = place.encodedBytes().size
    while (bytes >= PATH_MAX_BYTES) bytes -= names[--known].encodedBytes().size + 1
    val head = place.root().withNames(names.subList(0, known))
    val whole = known == names.size
    val opened = held(head, toList && whole)
    val placed = opened.closedOnFailure { opened.placeOrNull() }
    if (placed == head) return if (whole) opened else opened.descend(names.drop(known), toList)
    opened.close()
    val root = held(place.root(), toList && names.isEmpty())
    return if (names.isEmpty()) root else root.descend(names, toList)
}

private fun FolderOpener.held(
    path: Path,
    toList: Boolean,
): OpenFolder = this(path, false, toList) ?: error(NONE_HELD)

/** The folder at the end of [names] below this one, which is closed, as each on the way is. */
private fun OpenFolder.descend(
    names: List<OsString>,
    toList: Boolean,
): OpenFolder {
    var folder = this
    for ((val at = index, val name = value) in names.withIndex()) {
        val last = at == names.lastIndex
        folder = folder.use { it.open(Path("").entry(name), followLast = false, toList = toList && last) }
    }
    return folder
}

/** What [block] answers, this folder closed when it throws. */
internal inline fun <T> OpenFolder.closedOnFailure(block: () -> T): T = try {
    block()
} catch (e: Throwable) {
    close()
    throw e
}

/** What was at [place] is somewhere else by now. */
internal class FolderMoved(val place: Path) : Exception("$place is no longer the folder it was")

/** Whether this failure to open a folder at its place says that something else is there, not that nothing is. */
internal fun Throwable.meansReplaced(): Boolean = when {
    this is FolderMoved -> true
    ioCause() == SystemCause.Loop -> true
    ioCause() != SystemCause.NotFound -> false
    else -> (this as? OsCallFailure)?.errno.let { it != null && it != Errno.ENOENT.valueHere() }
}

/** Whether this failure to read a link says that what is there is none. */
internal fun Throwable.saysNoLink(): Boolean =
    (this as? OsCallFailure)?.errno.let { it != null && it == Errno.EINVAL.valueHere() }

/** What following a link came to: what is there, and its [place], or null for something no path names. */
internal class Landing(
    val info: FileInfo,
    val place: Path?,
)

/**
 * Follows the link at [name] in this folder, which is at [place]: each folder on the way is opened and asked where it
 * is, and what the last link leads to is looked up in the folder held, so [Landing.place] and [Landing.info] are one
 * thing's. A folder is asked for its own name too, which a link may spell in another case. The place of what is no
 * folder is told only with [placeFiles]. [resolved] is where the system says the link leads, or null.
 */
internal fun OpenFolder.follow(
    name: OsString,
    place: Path,
    placeFiles: Boolean,
    places: Places,
    resolved: () -> Path?,
): Landing {
    var folder = this
    var folderPlace: Path? = place
    var last = name
    try {
        repeat(LINKS_FOLLOWED) {
            val target = folder.readLink(last)
            val path = Path(target)
            val lastStep = path.steps().lastOrNull()
            // A target such as `..`, `/` or `x/` names a folder and has no last name to look up in another.
            val endsAtFolder = lastStep == null || lastStep.isDotName() || folderOnlyEnd(target).isNotEmpty()
            val way = if (endsAtFolder) path else path.folderOrNull()
            try {
                if (target.isEmpty()) throw OsCallFailure(SystemCause.NotFound, path, "the link holds nothing")
                if (way != null) {
                    val next = folder.open(way, followLast = true, toList = false)
                    if (folder !== this) folder.close()
                    folder = next
                    folderPlace = null
                }
                if (endsAtFolder) return folder.landing(places, resolved)
                last = path.nameOrEmpty()
                val there = folder.statusOf(last)
                if (there.info.type == FileType.Directory) {
                    folder.landingAt(last, places, resolved)?.let { return it }
                }
                if (there.info.type != FileType.Symlink) {
                    if (there.info.type != FileType.Directory && !placeFiles) return Landing(there.info, place = null)
                    val above = folderPlace ?: places.of(folder) { resolved()?.folderOrDot() }
                    return Landing(there.info, above.entry(last))
                }
            } catch (e: Exception) {
                if (e.ioCause() != SystemCause.NotFound || endsAtFolder) throw e
                // The text of a link the kernel makes, as /proc/self/fd holds, may lead nowhere where the link does.
                return landingThrough(name, places) ?: throw e
            }
        }
        throw OsCallFailure(SystemCause.Loop, Path("").entry(name), "more than $LINKS_FOLLOWED links")
    } finally {
        if (folder !== this) folder.close()
    }
}

/** This folder as what a link led to. */
private fun OpenFolder.landing(
    places: Places,
    resolved: () -> Path?,
): Landing = Landing(status().info, places.of(this, resolved))

/** The folder [name] in this one as what a link led to, or null where this user may not open it. */
private fun OpenFolder.landingAt(
    name: OsString,
    places: Places,
    resolved: () -> Path?,
): Landing? {
    val opened = try {
        open(Path("").entry(name), followLast = false, toList = false)
    } catch (e: Exception) {
        if (e.ioCause() == SystemCause.Denied) return null
        throw if (e.meansReplaced()) FolderMoved(Path("").entry(name)) else e
    }
    return opened.use { it.landing(places, resolved) }
}

/** What the system itself reaches through the link [last], or null when that is nothing. */
private fun OpenFolder.landingThrough(
    last: OsString,
    places: Places,
): Landing? = try {
    val info = infoThrough(last)
    if (info.type != FileType.Directory) {
        Landing(info, place = null)
    } else {
        open(Path("").entry(last), followLast = true, toList = false).use { it.landing(places) { null } }
    }
} catch (e: Exception) {
    if (e.ioCause() == SystemCause.NotFound) null else throw e
}
