package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result

internal actual fun openAppendFile(
    path: Path,
    target: WriteTarget,
    permissions: Int?,
    newMode: Int,
): Result<AppendFile, FileError> = FfmFiles.calls().posix.opening(path, target).openAppend(permissions, newMode)
