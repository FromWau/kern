package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun tryOsLock(
    lockFile: Path,
    target: WriteTarget,
    permissions: Int?,
    newMode: Int,
): OsLock = FfmFiles.calls().posix.opening(lockFile, target).tryLock(permissions, newMode)
