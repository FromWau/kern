package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path

internal actual fun readLinkTarget(path: Path): OsString = FfmFiles.calls().posix.linkTargetAt(path)

internal actual fun linkTargetAsWritten(path: Path): OsString = readLinkTarget(path)

internal actual fun createLink(
    path: Path,
    target: Path,
): Exception? {
    val calls = try {
        FfmFiles.calls().posix
    } catch (e: NativeUnavailableFailure) {
        return e
    }
    val made = calls.symlinkAt(target.toOsString(), calls.workingDirectory, path.toOsString())
    return calls.failureOrNull(made, about = path)
}
