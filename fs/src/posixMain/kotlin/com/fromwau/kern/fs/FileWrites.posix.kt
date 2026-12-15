package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun createFolder(
    path: Path,
    mode: Int,
): FolderMade = if (makeFolderAt(WORKING_DIRECTORY, path.toOsString(), mode) == 0) {
    FolderMade.Made
} else {
    FolderMade.Refused(errnoFailure(about = path))
}
