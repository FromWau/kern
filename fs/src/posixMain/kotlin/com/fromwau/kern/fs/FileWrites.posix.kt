package com.fromwau.kern.fs

import kotlinx.io.files.Path

internal actual fun createFolder(
    path: Path,
    mode: Int,
): FolderMade = if (makeFolderAt(WORKING_DIRECTORY, path.toString(), mode) == 0) {
    FolderMade.Made
} else {
    FolderMade.Refused(errnoFailure(about = path))
}
