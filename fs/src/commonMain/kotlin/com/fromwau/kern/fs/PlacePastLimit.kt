package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.path.entry
import com.fromwau.kern.result.Result

/**
 * A folder names are looked up in by a path relative to it, so a place past the system's limit on a whole path can
 * still be reached. A link at a path's last name is never followed. Every call throws what the platform said.
 */
internal interface LookupFolder : AutoCloseable {
    fun ownInfo(name: Path): FileInfo

    fun readLink(name: Path): OsString

    /** The folder at [name] held open, or null where this platform can hold none so. */
    fun open(name: Path): LookupFolder?
}

/** The folder at [path] held open for lookups in it, no link followed at its last name; null as [LookupFolder.open]. */
internal expect fun openLookupFolder(path: Path): LookupFolder?

/** A [LookupFolder] whose names are looked up by [base] joined with them, until [release]. */
internal class PathLookupFolder(
    private val base: Path,
    private val release: () -> Unit,
) : LookupFolder {
    override fun ownInfo(name: Path): FileInfo = ownFileInfoAt(base / name)

    override fun readLink(name: Path): OsString = readLinkTarget(base / name)

    override fun open(name: Path): LookupFolder? = openLookupFolder(base / name)

    override fun close() = release()
}

/** Looks up places given as a root and the names below it, none of which is a link but maybe the last. */
internal interface Places : AutoCloseable {
    fun ownInfo(
        root: Path,
        names: List<OsString>,
    ): FileInfo

    fun ownType(
        root: Path,
        names: List<OsString>,
    ): FileType?

    fun readLink(
        root: Path,
        names: List<OsString>,
    ): OsString
}

/** Each place looked up by its whole path. */
internal object WholePaths : Places {
    override fun ownInfo(
        root: Path,
        names: List<OsString>,
    ): FileInfo = ownFileInfoAt(root.withNames(names))

    override fun ownType(
        root: Path,
        names: List<OsString>,
    ): FileType? = ownFileTypeAt(root.withNames(names))

    override fun readLink(
        root: Path,
        names: List<OsString>,
    ): OsString = readLinkTarget(root.withNames(names))

    override fun close() = Unit
}

internal fun Path.withNames(names: List<OsString>): Path = names.fold(this) { path, name -> path.entry(name) }

/**
 * Each place looked up from a folder held open on the way to it, opened again every [hopBytes] or after every name
 * where one is longer, so no path handed to the system grows with the way. Holds two descriptors at most.
 */
internal class PlacesByFolders(
    private val hopBytes: Int = HOP_BYTES,
) : Places {
    private var folder: LookupFolder? = null
    private var heldRoot: Path? = null
    private var held: List<OsString> = emptyList()

    override fun ownInfo(
        root: Path,
        names: List<OsString>,
    ): FileInfo {
        val rest = reach(root, names)
        return folder?.ownInfo(rest) ?: ownFileInfoAt(rest)
    }

    override fun ownType(
        root: Path,
        names: List<OsString>,
    ): FileType? = notFoundAsNull { ownInfo(root, names).type }

    override fun readLink(
        root: Path,
        names: List<OsString>,
    ): OsString {
        val rest = reach(root, names)
        return folder?.readLink(rest) ?: readLinkTarget(rest)
    }

    /** The folder at [names] below [root] itself, held open for the caller to close. */
    fun open(
        root: Path,
        names: List<OsString>,
    ): LookupFolder? {
        val rest = reach(root, names)
        return folder.open(rest)
    }

    /** Holds the last folder on the way to [names] that a hop ends at, answering the path from there. */
    private fun reach(
        root: Path,
        names: List<OsString>,
    ): Path {
        val onTheWay = root == heldRoot && held.size < names.size && names.subList(0, held.size) == held
        if (!onTheWay) {
            close()
            heldRoot = root
        }
        while (true) {
            var way = if (folder == null) root else Path("")
            var taken = 0
            for (name in names.subList(held.size, names.size)) {
                val next = way.entry(name)
                if (taken > 0 && next.encodedBytes().size > hopBytes) break
                way = next
                taken++
            }
            val reached = held.size + taken
            if (reached == names.size) return way
            val next = folder.open(way) ?: throw NoLookupFolder(way)
            folder?.close()
            folder = next
            held = names.subList(0, reached).toList()
        }
    }

    private fun LookupFolder?.open(name: Path): LookupFolder? = if (this == null) openLookupFolder(name) else open(name)

    override fun close() {
        folder?.close()
        folder = null
        heldRoot = null
        held = emptyList()
    }
}

/** This platform holds no folder to look names up in. */
private class NoLookupFolder(about: Path) : Exception("no folder held at $about")

/** How long a path a hop on the way to a place past the system's limit may be: far below Apple's 1024 bytes. */
internal const val HOP_BYTES = 512

/**
 * The real path of [path] where the system refuses to name it for its length, worked out a name at a time from folders
 * held open; null for any other path and where this platform cannot tell. The system takes no such path as a whole, so
 * it only tells places apart.
 */
internal fun realPathPastLimit(path: Path): Path? {
    val absolute = try {
        path.fromWorkingDirectory()
    } catch (_: Exception) {
        return null
    }
    val pending = absolute.steps() + folderOnlyEnd(absolute.toOsString())
    return PlacesByFolders().use { resolvedOrNull(RealFolder(absolute.root()), pending, it) }?.path
}

/** [resolved], or null where a lookup on the way failed. */
private fun resolvedOrNull(
    folder: RealFolder,
    pending: List<OsString>,
    places: Places,
): Resolved? = try {
    resolved(folder, pending, places)
} catch (_: Exception) {
    null
}

/** Why the system names no real path for [path], when that is its length; null for any other reason, or for none. */
internal fun WalkLookups.tooLongToName(path: Path): FileError.LookupError? = realPath(path).tooLongOrNull()

/** This failure when it is for the length of a path. */
internal fun Result<Path, FileError.LookupError>.tooLongOrNull(): FileError.LookupError? = when (this) {
    is Result.Success -> null
    is Result.Error -> error.takeIf { it is FileError.Inaccessible && it.cause == SystemCause.NameTooLong }
}

/**
 * [real], a real path the system takes as no whole, held open as [openWalkFolder] holds one: opened a name at a time,
 * so a link put on the way by now is never followed.
 */
internal fun holdPastLimit(real: Path): WalkHold = try {
    val held = PlacesByFolders(hopBytes = 0).use { it.open(real.root(), real.steps()) }
    if (held == null) WalkHold.ByPath else WalkHold.Held(LookupWalkFolder(held))
} catch (e: Exception) {
    // As ENOENT, ENOTDIR and ELOOP are to openWalkFolder.
    val moved = e.ioCause() == SystemCause.NotFound || e.ioCause() == SystemCause.Loop
    if (moved) WalkHold.Moved else WalkHold.ByPath
}

private class LookupWalkFolder(
    private val folder: LookupFolder,
) : WalkFolder {
    override fun ownInfo(entry: Path): Result<FileInfo, FileError.LookupError> =
        entry.ownInfoInHeld { name -> folder.ownInfo(Path("").entry(name)) }

    override fun close() = folder.close()
}
