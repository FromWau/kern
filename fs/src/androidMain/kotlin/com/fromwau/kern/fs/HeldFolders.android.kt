package com.fromwau.kern.fs

import android.system.ErrnoException
import android.system.Os
import com.fromwau.kern.path.Path

// Android has no call that opens a name inside an open folder, so a folder is reached by its path.
internal actual fun holdFolder(path: Path): HeldFolder = holdFolderByPath(path)

internal actual fun pinFolder(path: Path): FolderPin = byOsOrNio(
    path,
    followLast = false,
    os = { text -> pinByOs(path, text) },
    nio = { pinFolderByNio(path) },
)

private fun pinByOs(
    path: Path,
    text: String,
): FolderPin {
    val fd = try {
        Os.open(text, PIN_OPEN, 0)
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
