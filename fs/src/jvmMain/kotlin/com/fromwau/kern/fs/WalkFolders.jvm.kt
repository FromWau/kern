package com.fromwau.kern.fs

import com.fromwau.kern.ffm.AT_FDCWD
import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.result.Result

/**
 * Opens [real] as a folder with no link followed at its name, as linuxX64 does: a file, FIFO or link put there by now
 * fails the open instead of being opened.
 */
internal actual fun openWalkFolder(real: Path): WalkHold {
    val calls = FfmFiles.calls()
    return when (val opened = calls.openAt(AT_FDCWD, real.encodedBytes(), FOLDER_OPEN)) {
        is Opened.Fd -> WalkHold.Held(FdWalkFolder(calls, opened.fd))
        is Opened.Failed -> if (opened.errno.meansFolderMoved()) WalkHold.Moved else WalkHold.ByPath
    }
}

internal actual fun openLookupFolder(path: Path): LookupFolder? {
    val calls = FfmFiles.calls()
    // O_PATH, so a folder that may be searched but not listed is held too, as a lookup by path passes it.
    return when (val opened = calls.openAt(AT_FDCWD, path.encodedBytes(), FOLDER_OPEN or OpenFlag.PATH.bit)) {
        is Opened.Fd -> PathLookupFolder(Path("/proc/self/fd/${opened.fd}")) { calls.close(opened.fd) }
        is Opened.Failed -> throw calls.failure(opened.errno, path)
    }
}

/** A [WalkFolder] open as [fd], whose entries are looked up relative to it. */
private class FdWalkFolder(
    private val calls: FfmFiles,
    private val fd: Int,
) : WalkFolder {
    override fun ownInfo(entry: Path): Result<FileInfo, FileError.LookupError> =
        entry.ownInfoInHeld { name -> calls.ownInfoAt(fd, name.encodedBytes(), entry) }

    override fun close() {
        calls.close(fd)
    }
}
