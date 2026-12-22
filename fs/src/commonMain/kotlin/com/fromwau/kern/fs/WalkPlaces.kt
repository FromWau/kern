package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.path.entry

/** How a walk opens a folder, as [openFolder] does; a test can stand between. */
internal typealias FolderOpener = (path: Path, followLast: Boolean, toList: Boolean) -> OpenFolder?

/**
 * Where a folder was when the walk looked at it: its real path [place], [key] telling it from any other, and [above]
 * telling the folder it was looked up in, null where that is not known.
 */
internal class Seen(
    val place: Path,
    val key: FileKey,
    val above: FileKey?,
)

/**
 * The real path of this folder, asked of the open folder itself. Where the system names none, as past its limit on a
 * path, it is put together from the names the folders above have for it.
 */
internal fun OpenFolder.place(opener: FolderOpener): Path {
    placeOrNull()?.let { return it }
    val place = placeByFoldersAbove()
    // A folder above may have moved while the names were read, so they count only where they lead back here.
    val there = opener.openAt(place, toList = false).use { it.status().key }
    if (there != status().key) throw FolderMoved(place)
    return place
}

private fun OpenFolder.placeByFoldersAbove(): Path {
    val names = ArrayDeque<OsString>()
    var below: OpenFolder? = null
    try {
        while (true) {
            val folder = below ?: this
            val key = folder.status().key
            val above = folder.open(Path(PARENT_DIR), followLast = true, toList = true)
            below?.close()
            below = above
            if (above.status().key == key) return Path("/").withNames(names)
            val name = above.list().firstOrNull { above.keyOrNull(it) == key } ?: throw FolderMoved(Path(CURRENT_DIR))
            names.addFirst(name)
            above.placeOrNull()?.let { return it.withNames(names) }
        }
    } finally {
        below?.close()
    }
}

private fun OpenFolder.keyOrNull(name: OsString): FileKey? = try {
    statusOf(name).key
} catch (e: Exception) {
    if (e.ioCause() == SystemCause.NotFound) null else throw e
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
    if (opened.placeOrNull() == head) return if (whole) opened else opened.descend(names.drop(known), toList)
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

/**
 * The folder [seen] opened again to be listed: the one at its place, reached through no link, and still the same.
 * Throws [FolderMoved] for another.
 */
internal fun FolderOpener.openAgain(
    seen: Seen,
    toList: Boolean,
): OpenFolder {
    val opened = openAt(seen.place, toList)
    val now = opened.closedOnFailure { opened.status().key }
    if (now == seen.key) return opened
    opened.close()
    // A file system mounted there since, as an automounter does on the first open, is another folder at the same name.
    if (now.device == seen.key.device || seen.above == null) throw FolderMoved(seen.place)
    return openAt(seen.place.folderOrDot(), toList = false).use { above ->
        if (above.status().key != seen.above) throw FolderMoved(seen.place)
        above.open(Path("").entry(seen.place.nameOrEmpty()), followLast = false, toList = toList)
    }
}

/** The folder at [place] is another one by now, or none can be told to be there. */
internal class FolderMoved(place: Path) : Exception("$place is no longer the folder it was")

/** Whether this failure to open a folder at its place says that something else is there, not that nothing is. */
internal fun Throwable.meansReplaced(): Boolean = when {
    this is FolderMoved -> true
    ioCause() == SystemCause.Loop -> true
    ioCause() != SystemCause.NotFound -> false
    else -> (this as? OsCallFailure)?.errno.let { it != null && it != Errno.ENOENT.valueHere() }
}

/** What following a link came to: what is there, and where, as [seen], or null for something no path names. */
internal class Landing(
    val info: FileInfo,
    val seen: Seen?,
)

/**
 * Follows the link at [name] in this folder, which is at [place]: each folder on the way is opened and asked where it
 * is, and what the last link leads to is looked up in the folder held, so [Landing.seen] and [Landing.info] are one
 * thing's. The place of what is no folder is told only with [placeFiles].
 */
internal fun OpenFolder.follow(
    name: OsString,
    place: Path,
    placeFiles: Boolean,
    opener: FolderOpener,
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
                if (endsAtFolder) return folder.landing(opener)
                last = path.nameOrEmpty()
                val there = folder.statusOf(last)
                if (there.info.type != FileType.Symlink) {
                    if (there.info.type != FileType.Directory && !placeFiles) return Landing(there.info, seen = null)
                    val above = folderPlace ?: folder.place(opener)
                    val aboveKey = if (there.info.type == FileType.Directory) folder.status().key else null
                    return Landing(there.info, Seen(above.entry(last), there.key, aboveKey))
                }
            } catch (e: Exception) {
                if (e.ioCause() != SystemCause.NotFound || endsAtFolder) throw e
                // The text of a link the kernel makes, as /proc/self/fd holds, may lead nowhere where the link does.
                return landingThrough(name, opener) ?: throw e
            }
        }
        throw OsCallFailure(SystemCause.Loop, Path("").entry(name), "more than $LINKS_FOLLOWED links")
    } finally {
        if (folder !== this) folder.close()
    }
}

/** This folder as what a link led to. */
private fun OpenFolder.landing(opener: FolderOpener): Landing {
    val own = status()
    return Landing(own.info, Seen(place(opener), own.key, above = null))
}

/** What the system itself reaches through the link [last], or null when that is nothing. */
private fun OpenFolder.landingThrough(
    last: OsString,
    opener: FolderOpener,
): Landing? = try {
    val info = infoThrough(last)
    if (info.type != FileType.Directory) {
        Landing(info, seen = null)
    } else {
        open(Path("").entry(last), followLast = true, toList = false).use { it.landing(opener) }
    }
} catch (e: Exception) {
    if (e.ioCause() == SystemCause.NotFound) null else throw e
}
