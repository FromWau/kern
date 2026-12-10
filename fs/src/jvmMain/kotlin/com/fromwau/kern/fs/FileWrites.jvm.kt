package com.fromwau.kern.fs

import kotlinx.io.files.Path
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files

internal actual fun createFolder(
    path: Path,
    mode: Int,
): FolderMade = try {
    val folder = path.toNio()
    if (hasPosixView) {
        Files.createDirectory(folder, createdWithMode(mode))
    } else {
        Files.createDirectory(folder)
    }
    FolderMade.Made
} catch (e: FileAlreadyExistsException) {
    FolderMade.Refused(alreadyExists = true, e)
}
