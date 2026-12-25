package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import kotlinx.io.RawSource

/** [FileCalls] through the C library's [calls], asked for with each call: where there are none that throws why. */
internal class PosixFileCalls(private val calls: () -> PosixCalls) : FileCalls {
    override fun source(path: Path): RawSource = openFileSource(path)

    override fun list(folder: Path): Collection<Path> = calls().namesAt(folder).map { folder / it }

    override fun delete(
        path: Path,
        mustExist: Boolean,
    ) {
        val failure = calls().remove(path) ?: return
        if (mustExist || failure.ioCause != SystemCause.NotFound) throw failure
    }

    override fun move(
        from: Path,
        to: Path,
    ) {
        calls().rename(from, to)?.let { throw it }
    }
}

/**
 * Removes the file, link or empty folder at [path], or answers why it is still there. As Apple's `remove` does, this
 * looks first, since not every system refuses to `unlink` a folder for root.
 */
internal fun PosixCalls.remove(path: Path): OsCallFailure? {
    val name = path.toOsString()
    val removed = when (val found = statusAt(workingDirectory, name, followLast = false)) {
        is Answer.Failed -> -found.errno
        is Answer.Given -> removeAt(workingDirectory, name, isFolder = found.value.type == FileType.Directory)
    }
    return failureOrNull(removed, about = path)
}

/** Removes the file or link at [path], or answers why it is still there. */
internal fun PosixCalls.unlink(path: Path): OsCallFailure? =
    failureOrNull(removeAt(workingDirectory, path.toOsString(), isFolder = false), about = path)

/** Renames [from] to [to], replacing a file or link there, or answers why not. */
internal fun PosixCalls.rename(
    from: Path,
    to: Path,
): OsCallFailure? {
    val renamed = renameAt(workingDirectory, from.toOsString(), workingDirectory, to.toOsString())
    return failureOrNull(renamed, about = from)
}

/** Makes [path] a symlink holding [target] as given, or answers why not. */
internal fun PosixCalls.symlink(
    path: Path,
    target: Path,
): OsCallFailure? = failureOrNull(symlinkAt(target.toOsString(), workingDirectory, path.toOsString()), about = path)

/** Forces the entries of [directory] to the disk, or answers why not. */
internal fun PosixCalls.syncFolder(directory: Path): OsCallFailure? {
    val folder = openAt(workingDirectory, directory.toOsString(), openFlags.closeOnExec)
    if (folder < 0) return failure(-folder, about = directory)
    val synced = sync(folder)
    close(folder)
    return failureOrNull(synced, about = directory)
}

/** Makes the folder [path] with the permission bits [mode]. */
internal fun PosixCalls.makeFolder(
    path: Path,
    mode: Int,
): FolderMade = folderMade(makeFolderAt(workingDirectory, path.toOsString(), mode), about = path)
