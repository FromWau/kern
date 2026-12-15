package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path

internal actual fun readLinkTarget(path: Path): OsString =
    FfmFiles.here?.readLinkTarget(path) ?: nioCall(path, followLast = false) { readLinkTargetByNio(path) }

internal actual fun createLink(
    path: Path,
    target: Path,
): Exception? {
    val calls = FfmFiles.here ?: return createLinkByNio(path, target)
    return calls.symlink(path, target)
}
