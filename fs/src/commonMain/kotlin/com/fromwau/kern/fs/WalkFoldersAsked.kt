package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.entry
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrElse

/** How [ListedSpelling] asks folders about their names, each call throwing [NameUntold] for one that failed. */
internal interface FoldersAsked {
    /** What [ask] answers of the folder at the place [folder]. */
    fun <T> at(
        folder: Path,
        ask: (FolderAsked) -> T,
    ): T
}

/** One folder of [FoldersAsked]. */
internal interface FolderAsked {
    /** As [WalkLookups.tellsListedNames] has it. */
    val tellsListedNames: Boolean

    fun info(): FileInfo

    /** What tells this folder from any other, or null for none. */
    fun key(): FileKey?

    fun list(): Set<OsString>

    /** What is at [name] itself, or null where nothing is. */
    fun statusOrNull(name: OsString): EntryStatus?

    /** The key of what is at [name] itself, or null where it has none or may not be looked up. */
    fun keyOrNull(name: OsString): FileKey?
}

/** Each folder asked by its path. */
internal class FoldersByPath(private val lookups: WalkLookups) : FoldersAsked {
    override fun <T> at(
        folder: Path,
        ask: (FolderAsked) -> T,
    ): T = ask(At(folder))

    private inner class At(private val folder: Path) : FolderAsked {
        override val tellsListedNames: Boolean get() = lookups.tellsListedNames

        override fun info(): FileInfo = lookups.ownInfo(folder).getOrElse { throw NameUntold(it) }

        override fun key(): FileKey? = lookups.keyOrNull(folder)

        override fun list(): Set<OsString> = lookups.list(folder).getOrElse { throw NameUntold(it.about(folder)) }
            .mapTo(mutableSetOf()) { it.nameOrEmpty() }

        override fun statusOrNull(name: OsString): EntryStatus? = when (val own = lookups.ownInfo(folder.entry(name))) {
            is Result.Success -> EntryStatus(own.value, keyOrNull(name) ?: FileKey(device = 0, inode = 0))
            is Result.Error if own.error is FileError.NotFound -> null
            is Result.Error -> throw NameUntold(own.error)
        }

        override fun keyOrNull(name: OsString): FileKey? = lookups.keyOrNull(folder.entry(name))
    }
}

/** Each folder held open while it is asked, at its place as [places] opens it. */
internal class FoldersHeld(
    private val lookups: WalkLookups,
    private val places: Places,
) : FoldersAsked {
    override fun <T> at(
        folder: Path,
        ask: (FolderAsked) -> T,
    ): T = asked(folder) { places.open(folder, toList = false).use { ask(At(folder, it)) } }

    private inline fun <T> asked(
        path: Path,
        ask: () -> T,
    ): T = try {
        ask()
    } catch (e: NameUntold) {
        throw e
    } catch (e: Exception) {
        throw NameUntold(lookups.plainPlace(path).lookupFailure(lookups.plainFailure(e)))
    }

    private inner class At(
        private val at: Path,
        private val folder: OpenFolder,
    ) : FolderAsked {
        override val tellsListedNames: Boolean get() = lookups.tellsListedNames

        override fun info(): FileInfo = asked(at) { folder.status().info }

        override fun key(): FileKey? = asked(at) { folder.status().key.takeIf { it.tellsFiles() } }

        override fun list(): Set<OsString> = asked(at) { places.open(at, toList = true).use { it.list().toSet() } }

        override fun statusOrNull(name: OsString): EntryStatus? = asked(at.entry(name)) { folder.statusOrNull(name) }

        override fun keyOrNull(name: OsString): FileKey? = try {
            statusOrNull(name)?.key?.takeIf { it.tellsFiles() }
        } catch (e: NameUntold) {
            if (e.error.isLasting()) null else throw e
        }
    }
}

/**
 * The key of what is at [path] itself, or null where it has none or may not be looked up: a system that numbers no
 * files gives each a 0. Throws [NameUntold] for a lookup that failed otherwise.
 */
internal fun WalkLookups.keyOrNull(path: Path): FileKey? =
    ownKey(path).getOrElse { if (it.isLasting()) null else throw NameUntold(it) }?.takeIf { it.tellsFiles() }

/** The real path of [path], or null where nothing has one, and [NameUntold] where it has one that was not told. */
internal fun WalkLookups.realOrUntold(path: Path): Path? = realOrUnless(path) { it.leavesPlaceUntold() }

/** The real path of [path], or null where telling it failed, and [NameUntold] where that failure [isUntold]. */
internal inline fun WalkLookups.realOrUnless(
    path: Path,
    isUntold: (FileError.LookupError) -> Boolean,
): Path? = realOrNull(path) ?: when (val real = realPath(path)) {
    is Result.Success -> real.value
    is Result.Error -> if (isUntold(real.error)) throw NameUntold(real.error) else null
}

/** What a place is called was not told, for [error]. */
internal class NameUntold(val error: FileError.LookupError) : Exception("$error")

/** Whether this says that a path is gone or may not be looked at, so asking again would tell no more. */
internal fun FileError.isLasting(): Boolean = when (this) {
    is FileError.NotFound, is FileError.NotADirectory -> true
    is FileError.Inaccessible -> cause == SystemCause.Denied || cause == SystemCause.NotFound
    else -> false
}

/** Whether what failed so may have a real path all the same. Some Windows volumes name none, for other causes. */
internal fun FileError.leavesPlaceUntold(): Boolean = this is FileError.Inaccessible && when (cause) {
    SystemCause.NameTooLong, SystemCause.TooManyOpenFiles, SystemCause.NoResources, SystemCause.InputOutput,
    SystemCause.Interrupted, SystemCause.WouldBlock, SystemCause.Busy,
    -> true
    else -> false
}

/** This error told of [path], which the caller knows, rather than of what was looked up for it. */
internal fun FileError.about(path: Path): FileError.LookupError = when (this) {
    is FileError.NotFound -> FileError.NotFound(path)
    is FileError.Inaccessible -> copy(path = path)
    is FileError.LookupError -> this
    else -> FileError.Inaccessible(path, SystemCause.Other, null)
}

internal fun FileKey.tellsFiles(): Boolean = inode != 0L || inodeHigh != 0L

internal fun OpenFolder.statusOrNull(name: OsString): EntryStatus? = try {
    statusOf(name)
} catch (e: Exception) {
    if (e.ioCause() == SystemCause.NotFound) null else throw e
}
