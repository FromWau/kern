package com.fromwau.kern.fs

import com.fromwau.kern.ffm.AT_FDCWD
import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes

internal actual fun holdFolder(path: Path): HeldFolder = FfmFiles.calls().posix.holdFolder(path)

internal actual fun pinFolder(path: Path): FolderPin = FfmFiles.calls().posix.pinFolder(path)

/** Why the folder at [path] is not held, from the [errno] its open left. */
private fun FfmFiles.notHeld(
    errno: Int,
    path: Path,
): Exception = if (errno.meansFolderMoved()) LevelMoved(path) else failure(errno, path)

internal actual fun holdDescriptor(
    at: Path,
    about: Path,
): HeldDescriptor {
    val calls = FfmFiles.calls()
    return when (val opened = calls.openAt(AT_FDCWD, at.encodedBytes(), PIN_OPEN)) {
        is Opened.Fd -> HeldDescriptor(opened.fd) { calls.close(opened.fd) }
        is Opened.Failed -> throw calls.notHeld(opened.errno, about)
    }
}

internal actual fun holdFile(
    at: Path,
    flags: Int,
    mode: Int,
): FileHold {
    val calls = FfmFiles.calls()
    return when (val opened = calls.openAt(AT_FDCWD, at.encodedBytes(), flags or OpenFlag.CLOEXEC.bit, mode)) {
        is Opened.Fd -> FileHold.Held(HeldDescriptor(opened.fd) { calls.close(opened.fd) })
        is Opened.Failed -> FileHold.Refused(opened.errno, calls.reason(opened.errno))
    }
}
