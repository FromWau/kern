package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.result.Result
import kotlinx.io.files.Path

/**
 * Opens [real] as a folder with no link followed at its name, as linuxX64 does: a file, FIFO or link put there by now
 * fails the open instead of being opened.
 */
internal actual fun openWalkFolder(real: Path): WalkHold {
    val calls = FfmFiles.here ?: return WalkHold.ByPath
    val flags = OpenFlag.RDONLY.bit or OpenFlag.DIRECTORY.bit or OpenFlag.NOFOLLOW.bit or OpenFlag.CLOEXEC.bit
    return when (val opened = calls.openAt(AT_FDCWD, real.toString(), flags)) {
        is Opened.Fd -> WalkHold.Held(FdWalkFolder(calls, opened.fd))
        is Opened.Failed -> if (opened.errno in MOVED_ERRNOS) WalkHold.Moved else WalkHold.ByPath
    }
}

private val MOVED_ERRNOS = setOf(Errno.ENOENT, Errno.ELOOP, Errno.ENOTDIR).map { it.linux }.toSet()

/** A [WalkFolder] open as [fd], whose entries are looked up relative to it. */
private class FdWalkFolder(
    private val calls: FfmFiles,
    private val fd: Int,
) : WalkFolder {
    override fun ownInfo(entry: Path): Result<FileInfo, FileError.LookupError> =
        entry.ownInfoInHeld { name -> calls.ownInfoAt(fd, name, entry) }

    override fun close() {
        calls.close(fd)
    }
}
