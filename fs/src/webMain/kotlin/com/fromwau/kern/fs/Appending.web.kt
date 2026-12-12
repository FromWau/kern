package com.fromwau.kern.fs

import com.fromwau.kern.result.Result
import kotlinx.io.files.Path

internal actual fun openAppendFile(
    path: Path,
    permissions: Int?,
    newMode: Int,
): Result<AppendFile, FileError> = TODO("Node: Task 4")
