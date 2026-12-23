package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * One folder a [Writer] has opened on its way to a name, [path] being its real path. Every name a call takes is one
 * entry in this folder, and a symlink at it is never followed: the writer follows one only where it stays below its
 * boundary. Linux, macOS, iOS and, with `/proc`, the JVM and Android hold the folder open, so a folder on the way
 * swapped for a link after it was opened is never entered; elsewhere it is reached by its path. Every call throws what
 * the platform said.
 */
internal interface Level : WriteFolder, HeldFolder {
    /** This folder's real path, which no link leads through. */
    val path: Path

    /** [info] of this folder itself. */
    fun info(): FileInfo

    /** What tells this folder from any other, as [fileKeyOrNull] reads it, or null where the platform cannot tell. */
    fun key(): FileKey?

    /** What is at [name] itself, a link being [FileType.Symlink], or null when nothing is. */
    fun typeOf(name: OsString): FileType?

    /** [info] of what is at [name] itself, a link there described as the link. */
    fun infoOf(name: OsString): FileInfo

    override fun child(name: OsString): Level

    /** Makes the folder [name] with [mode], as [makeFolder] takes it; false when a folder is already there. */
    fun makeFolder(
        name: OsString,
        mode: Int,
    ): Boolean

    /** What the symlink at [name] holds, as written. */
    fun readLinkTarget(name: OsString): OsString

    /** Makes [name] a symlink holding [target], without replacing anything. */
    fun createLink(
        name: OsString,
        target: Path,
    )

    /** Moves what is at [from] itself to [toName] in [to], in one step, replacing a file or link there. */
    fun move(
        from: OsString,
        to: Level,
        toName: OsString,
    )

    /** [renameNoReplace] from [from] to [to] in this folder. */
    fun renameNoReplace(
        from: OsString,
        to: OsString,
    ): NoReplaceRename

    /** [openAppendFile] of [name], which is a regular file or nothing. */
    fun openAppend(
        name: OsString,
        permissions: Int?,
        newMode: Int,
    ): Result<AppendFile, FileError>

    /** [tryOsLock] of the lock file [name], which is a regular file or nothing. */
    fun tryLock(
        name: OsString,
        permissions: Int?,
        newMode: Int,
    ): OsLock
}

/**
 * A folder held for one call to read and remove its entries by name. Linux, macOS, iOS, the JVM and, with `/proc`,
 * Android hold it open, so each name is read and removed in that folder even after it is moved or swapped for a link;
 * elsewhere it is reached by its path. Every call throws what the platform said.
 */
internal interface HeldFolder : AutoCloseable {
    /** The names in this folder, `.` and `..` left out. */
    fun list(): List<OsString>

    /** The folder at [name], never through a link; [LevelMoved] when no folder is there by now. */
    fun child(name: OsString): HeldFolder

    /** Removes what is at [name] itself: the empty folder there when [folder], otherwise the file or link. */
    fun remove(
        name: OsString,
        folder: Boolean,
    )
}

/**
 * The folder at [path], a link on the way followed but not one at its last name, held as [HeldFolder] says.
 * Throws [LevelMoved] when no folder is there reached so, or why it could not be opened.
 */
internal expect fun holdFolder(path: Path): HeldFolder

/** [holdFolder] where this platform holds no folder open: reached by [path] for each call. */
internal fun holdFolderByPath(path: Path): HeldFolder {
    if (ownFileTypeAt(path) != FileType.Directory) throw LevelMoved(path)
    return PathLevel(path)
}

/**
 * Holds the folder at [path] open until closed, so its inode cannot be freed and given to a new folder there while a
 * [Writer] still tells its root by (device, inode). Linux and Android hold it with `O_PATH`, which needs no read
 * permission. Elsewhere it is held readable; Windows native, Node on Windows and WASI, which cannot tell a Windows
 * host, hold nothing. Throws [LevelMoved] when no folder is there, or why it could not be opened.
 */
internal expect fun pinFolder(path: Path): FolderPin

/** A folder [pinFolder] holds open until closed. */
internal class FolderPin(
    /** What tells the folder held from any other, as [Level.key] reads it, or null where nothing is held or read. */
    val key: FileKey?,
    private val release: () -> Unit,
) : AutoCloseable {
    override fun close() = release()
}

/** Called by each [pinFolder] of a writer's folder while it is set, with its path, once its key is read. */
@OptIn(ExperimentalAtomicApi::class)
internal val testBeforePin = AtomicReference<((Path) -> Unit)?>(null)

/**
 * [pinFolder] of [path], the folder whose key a writer read as [expected], so the folder it checks against is the folder
 * it holds: [LevelMoved] when the folder held is another by now. Its key is the held folder's own, or [expected] where
 * nothing is held.
 */
@OptIn(ExperimentalAtomicApi::class)
internal fun pinFolder(
    path: Path,
    expected: FileKey?,
): FolderPin {
    testBeforePin.load()?.invoke(path)
    val pin = pinFolder(path)
    val held = pin.key ?: return FolderPin(expected, pin::close)
    if (expected == null || held == expected) return pin
    pin.close()
    throw LevelMoved(path)
}

/** [Level.readLinkTarget] as a path, which drops a trailing slash. */
internal fun Level.readLink(name: OsString): Path = Path(readLinkTarget(name))

/** What a [Level] looked up is not, by now, a folder reached without a link: it was moved, removed or replaced. */
internal class LevelMoved(path: Path) : Exception("$path is no longer the folder it was")

/** Whether a folder open failing with this errno found no folder at the name, or a link: it was moved or replaced. */
internal fun Int.meansFolderMoved(): Boolean = this in movedErrnos

private val movedErrnos: Set<Int> =
    listOf(Errno.ENOENT, Errno.ELOOP, Errno.ENOTDIR).mapNotNullTo(HashSet()) { it.valueHere() }

/**
 * The folder at [path], a real path, opened as a [Level] the way this platform opens one, no link followed on the way
 * where the platform holds it open. Throws [LevelMoved] when no folder is at [path] reached without a
 * link by now, or what the platform said.
 */
internal expect fun openLevel(path: Path): Level

/**
 * A [Level] reached by its [path], where kern has no way to name an entry of an open folder: Windows native, Node.js,
 * WASI, and the JVM and Android without `/proc`. A folder on the way that is swapped for a link between two calls is
 * followed.
 */
internal class PathLevel(override val path: Path) :
    Level,
    WriteFolder by PathFolder(path, followLinks = false) {
    override fun info(): FileInfo = fileInfoAt(path)

    override fun key(): FileKey? = fileKeyOrNull(path)

    override fun typeOf(name: OsString): FileType? = ownFileTypeAt(pathOf(name))

    override fun infoOf(name: OsString): FileInfo = ownFileInfoAt(pathOf(name))

    override fun child(name: OsString): Level {
        val folder = pathOf(name)
        if (ownFileTypeAt(folder) != FileType.Directory) throw LevelMoved(folder)
        return PathLevel(folder)
    }

    override fun makeFolder(
        name: OsString,
        mode: Int,
    ): Boolean = makeFolder(pathOf(name), mode)

    override fun readLinkTarget(name: OsString): OsString = readLinkTarget(pathOf(name))

    override fun createLink(
        name: OsString,
        target: Path,
    ) {
        createLink(pathOf(name), target)?.let { throw it }
    }

    override fun remove(
        name: OsString,
        folder: Boolean,
    ) {
        val entry = pathOf(name)
        if (isSymlink(entry)) {
            deleteLink(entry)?.let { throw it }
            return
        }
        fileCalls.delete(entry, mustExist = true)
    }

    override fun move(
        from: OsString,
        to: Level,
        toName: OsString,
    ) {
        moveLink(pathOf(from), to.pathOf(toName))?.let { throw it }
    }

    override fun renameNoReplace(
        from: OsString,
        to: OsString,
    ): NoReplaceRename = renameNoReplace(pathOf(from), pathOf(to))

    override fun list(): List<OsString> = fileCalls.list(path).mapNotNull { it.nameOrNull() }

    override fun openAppend(
        name: OsString,
        permissions: Int?,
        newMode: Int,
    ): Result<AppendFile, FileError> =
        openAppendFile(pathOf(name), WriteTarget(pathOf(name), followLinks = false), permissions, newMode)

    override fun tryLock(
        name: OsString,
        permissions: Int?,
        newMode: Int,
    ): OsLock = tryOsLock(pathOf(name), WriteTarget(pathOf(name), followLinks = false), permissions, newMode)

    override fun close() = Unit
}

/** [openLevel] by path, for the platforms whose [Level] is a [PathLevel]. */
internal fun openPathLevel(path: Path): Level {
    val real = try {
        realPath(path)
    } catch (e: Exception) {
        // As a held folder's open: nothing there, a link loop or a file on the way means it moved.
        val cause = e.causeAt(path)
        val moved = cause == SystemCause.NotFound || cause == SystemCause.Loop || probePath(path) == PathProbe.Absent
        throw if (moved) LevelMoved(path) else e
    }
    if (real != path || ownFileTypeAt(path) != FileType.Directory) throw LevelMoved(path)
    return PathLevel(path)
}
