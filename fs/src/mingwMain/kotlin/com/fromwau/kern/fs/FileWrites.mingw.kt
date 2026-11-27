package com.fromwau.kern.fs

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import kotlinx.io.files.Path
import platform.windows.ERROR_ALREADY_EXISTS
import com.fromwau.kern.fs.win32.kern_fs_CreateDirectoryW as CreateDirectoryW

// A Windows folder takes its access rules from the folder it is made in, so there is no mode to make it with.
@OptIn(ExperimentalForeignApi::class)
internal actual fun makeFolder(
    path: Path,
    mode: Int,
): Boolean {
    if (CreateDirectoryW(path.windowsName(), null) != 0) return true
    val code = lastWindowsError()
    if (code == ERROR_ALREADY_EXISTS.convert<UInt>() && isFolderAt(path)) return false
    throw windowsFailure(code, path)
}

internal actual fun whyNotDeleted(path: Path, failure: Exception): Exception? = failure
