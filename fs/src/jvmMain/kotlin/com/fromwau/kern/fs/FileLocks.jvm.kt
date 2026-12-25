package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun tryOsLock(
    lockFile: Path,
    target: WriteTarget,
    permissions: Int?,
    newMode: Int,
): OsLock = FfmFiles.calls().posix.opening(lockFile, target).tryLock(permissions, newMode)

public actual fun fileKeyOrNull(path: Path): FileKey? = try {
    fileKeyAt(path)
} catch (_: Exception) {
    null
}

internal actual fun fileKeyAt(path: Path): FileKey? = FfmFiles.calls().posix.statusOf(path, followLinks = true).key
