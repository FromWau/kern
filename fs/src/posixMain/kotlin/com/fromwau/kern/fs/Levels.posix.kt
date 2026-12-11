@file:OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Result
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.io.files.Path
import platform.posix.ENOENT
import platform.posix.O_CLOEXEC
import platform.posix.O_DIRECTORY
import platform.posix.O_NOFOLLOW
import platform.posix.O_RDONLY
import platform.posix.close
import platform.posix.closedir
import platform.posix.dup
import platform.posix.errno
import platform.posix.fdopendir
import platform.posix.fstat
import platform.posix.fsync
import platform.posix.rewinddir
import platform.posix.stat

/** Opened name by name with `O_NOFOLLOW` from the root, so no link is on the way. */
internal actual fun openLevel(path: Path): Level {
    var current = openAt(WORKING_DIRECTORY, "/", TRAVERSAL_OPEN, 0)
    if (current < 0) throw errnoFailure(about = path)
    for (name in path.names()) {
        val next = openAt(current, name, TRAVERSAL_OPEN, 0)
        val moved = next < 0 && errno.meansFolderMoved()
        val failure = if (next < 0) errnoFailure(about = path) else null
        close(current)
        if (moved) throw LevelMoved(path)
        if (failure != null) throw failure
        current = next
    }
    return DescriptorLevel(current, path, readable = TRAVERSAL_READS)
}

/** [path] opened with the links on the way followed, but not one at its last name. */
internal actual fun holdFolder(path: Path): HeldFolder {
    val opened = openAt(WORKING_DIRECTORY, path.toString(), FOLDER_OPEN, 0)
    if (opened >= 0) return DescriptorLevel(opened, path, readable = true)
    if (errno.meansFolderMoved()) throw LevelMoved(path)
    throw errnoFailure(about = path)
}

internal actual fun pinFolder(path: Path): FolderPin {
    val opened = openAt(WORKING_DIRECTORY, path.toString(), TRAVERSAL_OPEN, 0)
    if (opened < 0) {
        if (errno.meansFolderMoved()) throw LevelMoved(path)
        throw errnoFailure(about = path)
    }
    val key = keyOf(opened) ?: run {
        val failure = errnoFailure(about = path)
        close(opened)
        throw failure
    }
    return FolderPin(key) { close(opened) }
}

/**
 * How a writer opens a folder to hold it or to reach the names in it: as Rust's `Dir::open_for_traversal` does, never
 * through a link at its name.
 */
internal expect val TRAVERSAL_OPEN: Int

/** Whether a folder opened with [TRAVERSAL_OPEN] can be listed and synced through that descriptor itself. */
internal expect val TRAVERSAL_READS: Boolean

/** How [holdFolder] opens a folder: readable, never through a link at its name, and never handed to a child process. */
private val FOLDER_OPEN = O_RDONLY or O_DIRECTORY or O_NOFOLLOW or O_CLOEXEC

/** How a folder held open is opened again to read it. */
internal val READABLE_OPEN = O_RDONLY or O_DIRECTORY or O_CLOEXEC

/** A new descriptor that reads the folder open as [folder], for one opened with [TRAVERSAL_OPEN] that does not. */
internal expect fun reopenReadable(folder: Int): Int

/** What tells the file open as [descriptor] from any other, or null when its status cannot be read, errno saying why. */
private fun keyOf(descriptor: Int): FileKey? = memScoped {
    val info = alloc<stat>()
    if (fstat(descriptor, info.ptr) == 0) info.key() else null
}

/**
 * A [Level] held open as [descriptor], every name opened in it relative to it, never through a link. One not
 * [readable] is opened again readable for the calls that read the folder itself: [list] and [sync].
 */
private class DescriptorLevel(
    private val descriptor: Int,
    override val path: Path,
    private val readable: Boolean,
) : Level {
    override fun pathOf(name: String): Path = Path(path, name)

    private fun opening(name: String): Opening = Opening(pathOf(name), descriptor, name, followLinks = false)

    override fun openSource(
        name: String,
        streams: Boolean,
    ): FileSource = openSourceAt(opening(name), streams)

    override fun openSink(
        name: String,
        append: Boolean,
        permissions: Int?,
        newMode: Int,
    ): FileSink = openSinkAt(opening(name), append, permissions, newMode)

    override fun checkWritable(name: String) = checkWritableAt(opening(name))

    override fun createHeldFile(
        name: String,
        permissions: Int?,
        newMode: Int,
    ): HeldFile = createHeldFileAt(opening(name), permissions, newMode)

    override fun permissionBits(name: String): Int = ownStatus(name) { it.st_mode.toInt() and PERMISSION_BITS }

    override fun copyGroup(
        from: String,
        to: String,
    ): Boolean = memScoped {
        val source = alloc<stat>()
        val copy = alloc<stat>()
        val looked = statusAt(descriptor, from, source.ptr) == 0 && statusAt(descriptor, to, copy.ptr) == 0
        if (!looked) return@memScoped false
        // Asked only when the groups differ: a file system without groups, such as FAT, refuses any chown.
        source.st_gid == copy.st_gid || changeGroupAt(descriptor, to, source.st_gid) == 0
    }

    override fun backUp(
        from: String,
        to: String,
        ownerOnly: Boolean,
    ): HeldFile = copyFile(from, to, ownerOnly)

    override fun rename(
        from: String,
        to: String,
    ) {
        if (renameAt(descriptor, from, descriptor, to) != 0) throw errnoFailure(about = pathOf(from))
    }

    override fun delete(name: String) {
        if (removeAt(descriptor, name, isFolder = false) != 0 && errno != ENOENT) {
            throw errnoFailure(about = pathOf(name))
        }
    }

    override fun isGone(name: String): Boolean = memScoped {
        statusAt(descriptor, name, alloc<stat>().ptr) != 0 && errno == ENOENT
    }

    override fun sync(): Exception? {
        val synced = if (readable) descriptor else reopenReadable(descriptor)
        if (synced < 0) return errnoFailure(about = path)
        val failure = if (retryingInterrupted { fsync(synced) } == 0) null else errnoFailure(about = path)
        if (!readable) close(synced)
        return failure
    }

    override fun info(): FileInfo = fileInfoOf(descriptor, path)

    override fun key(): FileKey = keyOf(descriptor) ?: throw errnoFailure(about = path)

    override fun typeOf(name: String): FileType? = memScoped {
        val info = alloc<stat>()
        if (statusAt(descriptor, name, info.ptr) == 0) return@memScoped fileTypeOfMode(info.st_mode.toInt())
        if (errno == ENOENT) null else throw errnoFailure(about = pathOf(name))
    }

    override fun infoOf(name: String): FileInfo = ownStatus(name) { it.toFileInfo() }

    /** What [read] takes from the status of [name] itself, throwing why it could not be looked up. */
    private fun <T> ownStatus(
        name: String,
        read: (stat) -> T,
    ): T = memScoped {
        val info = alloc<stat>()
        if (statusAt(descriptor, name, info.ptr) != 0) throw errnoFailure(about = pathOf(name))
        read(info)
    }

    override fun child(name: String): Level {
        val opened = openAt(descriptor, name, TRAVERSAL_OPEN, 0)
        if (opened >= 0) return DescriptorLevel(opened, pathOf(name), readable = TRAVERSAL_READS)
        if (errno.meansFolderMoved()) throw LevelMoved(pathOf(name))
        throw errnoFailure(about = pathOf(name))
    }

    override fun makeFolder(
        name: String,
        mode: Int,
    ): Boolean {
        val made = if (makeFolderAt(descriptor, name, mode) == 0) {
            FolderMade.Made
        } else {
            FolderMade.Refused(errnoFailure(about = pathOf(name)))
        }
        return made.madeOrThere { typeOf(name) == FileType.Directory }
    }

    override fun readLinkText(name: String): String = readLinkIn(descriptor, name, about = pathOf(name))

    override fun createLink(
        name: String,
        target: Path,
    ) {
        if (symlinkAt(target.toString(), descriptor, name) != 0) throw errnoFailure(about = pathOf(name))
    }

    override fun remove(
        name: String,
        folder: Boolean,
    ) {
        if (removeAt(descriptor, name, folder) != 0) throw errnoFailure(about = pathOf(name))
    }

    override fun move(
        from: String,
        to: Level,
        toName: String,
    ) {
        val toFolder = (to as DescriptorLevel).descriptor
        if (renameAt(descriptor, from, toFolder, toName) != 0) throw errnoFailure(about = pathOf(from))
    }

    override fun renameNoReplace(
        from: String,
        to: String,
    ): NoReplaceRename = renameNoReplaceAt(descriptor, from, to, about = pathOf(from))

    override fun list(): List<String> {
        // fdopendir takes over the descriptor it is handed and closes it, so it gets a copy of this one.
        val copy = if (readable) dup(descriptor) else reopenReadable(descriptor)
        if (copy < 0) throw errnoFailure(about = path)
        val stream = fdopendir(copy)
        if (stream == null) {
            val failure = errnoFailure(about = path)
            close(copy)
            throw failure
        }
        try {
            // A dup shares the read offset, so a listing before this one would leave the stream at its end.
            rewinddir(stream)
            return readNames(stream, path)
        } finally {
            closedir(stream)
        }
    }

    override fun openAppend(
        name: String,
        permissions: Int?,
        newMode: Int,
    ): Result<AppendFile, FileError> = openAppendFileAt(opening(name), permissions, newMode)

    override fun tryLock(
        name: String,
        permissions: Int?,
        newMode: Int,
    ): OsLock = tryOsLockAt(opening(name), permissions, newMode)

    override fun close() {
        close(descriptor)
    }
}

/** [renameNoReplace] of [from] to [to] in the folder open as [folder], [about] naming the file in a failure. */
internal fun renameNoReplaceAt(
    folder: Int,
    from: String,
    to: String,
    about: Path,
): NoReplaceRename {
    val failed = renameExclusiveAt(folder, from, to)
    return if (failed == 0) NoReplaceRename.Renamed else noReplaceFailure(failed, about)
}

/** What [errno] from a failed [renameExclusiveAt] means, [about] naming the file in a failure. */
internal fun noReplaceFailure(
    errno: Int,
    about: Path,
): NoReplaceRename {
    val known = Errno.hereOrNull(errno)
    return when {
        known == Errno.EEXIST -> NoReplaceRename.TargetTaken
        // An old kernel, or a file system that does not take the flag.
        known?.cause == SystemCause.Unsupported || known != null && known == renameFlagRefusal ->
            NoReplaceRename.Unavailable
        else -> NoReplaceRename.Failed(errnoFailure(about, errno))
    }
}

/** Renames [from] to [to] in the folder open as [folder] in one step that refuses a taken [to]: 0, or the errno. */
internal expect fun renameExclusiveAt(
    folder: Int,
    from: String,
    to: String,
): Int

/** The errno besides the [SystemCause.Unsupported] ones with which [renameExclusiveAt] refuses its flag, if any. */
internal expect val renameFlagRefusal: Errno?
