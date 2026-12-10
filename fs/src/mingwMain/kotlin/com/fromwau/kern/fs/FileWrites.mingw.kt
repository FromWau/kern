package com.fromwau.kern.fs

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.io.files.Path
import com.fromwau.kern.fs.win32.kern_fs_CreateDirectoryW as CreateDirectoryW

// A Windows folder takes its access rules from the folder it is made in, so there is no mode to make it with.
@OptIn(ExperimentalForeignApi::class)
internal actual fun createFolder(
    path: Path,
    mode: Int,
): FolderMade {
    if (CreateDirectoryW(path.windowsName(), null) != 0) return FolderMade.Made
    return FolderMade.Refused(windowsFailure(lastWindowsError(), path))
}

internal actual fun whyNotDeleted(path: Path, failure: Exception): Exception? = failure
