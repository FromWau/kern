package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import kotlinx.cinterop.ExperimentalForeignApi
import platform.windows.ERROR_ALREADY_EXISTS
import platform.windows.ERROR_FILE_EXISTS
import com.fromwau.kern.fs.win32.kern_fs_MoveFileExW as MoveFileExW

// Unverified on Windows: without MOVEFILE_REPLACE_EXISTING, a move onto an existing path is refused.
@OptIn(ExperimentalForeignApi::class)
internal actual fun renameNoReplace(
    from: Path,
    to: Path,
): NoReplaceRename {
    if (MoveFileExW(from.windowsName(), to.windowsName(), 0u) != 0) return NoReplaceRename.Renamed
    return when (val code = lastWindowsError()) {
        ERROR_ALREADY_EXISTS.toUInt(), ERROR_FILE_EXISTS.toUInt() -> NoReplaceRename.TargetTaken
        else -> NoReplaceRename.Failed(windowsFailure(code, about = from))
    }
}
