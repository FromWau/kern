package com.fromwau.kern.fs

import android.system.ErrnoException
import android.system.Os
import kotlinx.io.files.Path

// Android has no call that opens a name inside an open folder, so a folder is reached by its path.
internal actual fun holdFolder(path: Path): HeldFolder = holdFolderByPath(path)

internal actual fun pinFolder(path: Path): FolderPin {
    val fd = try {
        Os.open(path.toString(), PIN_OPEN, 0)
    } catch (e: ErrnoException) {
        if (e.errno.meansFolderMoved()) throw LevelMoved(path)
        throw e.typed(path)
    }
    val key = try {
        Os.fstat(fd).fileKey()
    } catch (e: ErrnoException) {
        closeQuietly(fd)
        throw e.typed(path)
    }
    return FolderPin(key) { closeQuietly(fd) }
}
