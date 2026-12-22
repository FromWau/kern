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
 * and what is below it from there.
 */
private class PlacesBelowRoot(
    opener: FolderOpener,
    private val root: Path,
    private val rootPlace: Path,
) : Places(opener) {
    /** Places outside the root where a link led and this process finds something else, or nothing. */
    private val unreachable = mutableSetOf<Path>()

    override fun open(
        place: Path,
        toList: Boolean,
    ): OpenFolder {
        if (!place.startsWith(rootPlace)) {
            if (unreachable.any { place.startsWith(it) }) {
                throw OsCallFailure(SystemCause.Other, place, "this path leads to something else here")
            }
            return opener.openAt(place, toList)
        }
        val names = place.steps().drop(rootPlace.steps().size)
        val top = opener(root, true, toList && names.isEmpty()) ?: error(NONE_HELD)
        val now = top.placeOrNull()
        if (now != null && now != rootPlace) {
            top.close()
            throw FolderMoved(root)
        }
        return top.descend(names, toList)
    }

    override fun of(
        folder: OpenFolder,
        resolved: () -> Path?,
    ): Path {
        val place = super.of(folder, resolved)
        // The same path can be another folder's here, so it counts only where it leads back.
        if (!place.startsWith(rootPlace)) {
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

/** This name without its case, so names that differ only in that are equal. */
internal fun OsString.folded(): String {
    val text = toString()
    return CharArray(text.length) { text[it].uppercaseChar().lowercaseChar() }.concatToString()
}

/** This name with the case of each letter the other way, or null where that is no other name or cannot be told. */
internal fun OsString.inOtherCaseOrNull(): OsString? {
    val text = toStringOrNull() ?: return null
    val other = CharArray(text.length) {
        if (text[it].isUpperCase()) text[it].lowercaseChar() else text[it].uppercaseChar()
    }
    return OsString(other.concatToString()).takeIf { it != this }
}

private fun OsString.isAscii(): Boolean = encodedBytes().all { it >= 0 }

/** Those of these, the names one folder lists, that differ only in case from one of [names] that is not listed. */
internal fun List<OsString>.spellings(names: Set<OsString>): Set<OsString> {
    val folds = names.unlistedIn(this).mapTo(mutableSetOf()) { it.folded() }
    return if (folds.isEmpty()) emptySet() else filterTo(mutableSetOf()) { it.folded() in folds }
}

private fun Set<OsString>.unlistedIn(listed: List<OsString>): Set<OsString> {
    val unlisted = toMutableSet()
    for (name in listed) unlisted -= name
    return unlisted
}

/**
 * The names this folder lists the entries [names] by where it lists them by others, as one that ignores case may, from
 * one listing. The folder has to be open to be listed.
 */
internal fun OpenFolder.spellings(names: Set<OsString>): Set<OsString> {
    val listed = list()
    val inCase = listed.spellings(names)
    val folds = inCase.mapTo(mutableSetOf()) { it.folded() }
    val rest = names.unlistedIn(listed).filter { it.folded() !in folds }
    if (rest.isEmpty()) return inCase
    // Only beyond ASCII are there spellings that differ in more than case.
    val ascii = rest.all { it.isAscii() }
    val keys = rest.mapNotNullTo(mutableSetOf()) { keyOrNull(it) }
    if (keys.isEmpty()) return inCase
    return inCase + listed.filter { (!ascii || !it.isAscii()) && keyOrNull(it) in keys }
}

/** The [names] of the excluded files in one folder, and which others there may be spellings of them. */
internal class ExcludedNames(private val names: Set<OsString>) {
    private val byFold = names.groupBy { it.folded() }
    private val beyondAscii = names.filterNot { it.isAscii() }

    /** Those of these that differ from [name] only in case. */
    private fun inCase(name: OsString): List<OsString> = byFold[name.folded()].orEmpty()

    /** Those of these that [name] may be a spelling of that differs in more than case. */
    private fun beyondCase(name: OsString): Collection<OsString> = if (name.isAscii()) beyondAscii else names

    fun mayBe(name: OsString): Boolean = inCase(name).isNotEmpty() || beyondCase(name).isNotEmpty()

    /**
     * Whether [name] in [folder] is a spelling of one of these. [listed] answers whether the folder lists that very
     * name, as it does a file of its own, and throws where it cannot be listed.
     */
    fun isSpelling(
        name: OsString,
        folder: OpenFolder,
        listed: () -> Boolean,
    ): Boolean {
        val inCase = inCase(name)
        if (inCase.isEmpty()) {
            val others = beyondCase(name)
            if (others.isEmpty()) return false
            val isListed = try {
                listed()
            } catch (e: Exception) {
                if (folder.isOneOf(name, others)) throw e
                return false
            }
            return !isListed && folder.isOneOf(name, others)
        }
        if (!listed()) return true
        // One file with one hard link has one name, so the folder was changed since it was listed.
        return folder.statusOf(name).info.links == 1 && folder.isOneOf(name, inCase)
    }
}

/** Whether [name] and one of [others] are one file here, by another spelling or as hard links. */
private fun OpenFolder.isOneOf(
    name: OsString,
    others: Collection<OsString>,
): Boolean {
    val key = statusOf(name).key
    return others.any { keyOrNull(it) == key }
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

/** What was at [place] is somewhere else by now. */
internal class FolderMoved(place: Path) : Exception("$place is no longer the folder it was")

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
