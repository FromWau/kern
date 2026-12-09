package com.fromwau.kern.fs

import kotlinx.io.files.Path
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files

internal actual fun makeFolder(
    path: Path,
    mode: Int,
): Boolean = try {
    val folder = path.toNio()
    if (hasPosixView) {
        Files.createDirectory(folder, createdWithMode(mode))
    } else {
        Files.createDirectory(folder)
    }
    true
} catch (e: FileAlreadyExistsException) {
    if (isFolderAt(path)) false else throw e
}
