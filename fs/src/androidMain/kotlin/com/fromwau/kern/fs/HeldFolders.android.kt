package com.fromwau.kern.fs

import android.system.ErrnoException
import android.system.Os
import com.fromwau.kern.path.Path
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path as JavaPath

// Android has no call that opens a name inside an open folder, so a folder is reached by its path.
internal actual fun holdFolder(path: Path): HeldFolder = holdFolderByPath(path)

internal actual fun pinFolder(path: Path): FolderPin = byOsOrNio(
    path,
    os = { text -> pinByOs(path, text) },
    nio = { nio -> pinByNio(path, nio) },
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

/** [pinFolder] where java.nio has no open that holds a folder: nothing is held, the key read as an open sees it. */
private fun pinByNio(
    path: Path,
    nio: JavaPath,
): FolderPin {
    val attributes = try {
        Files.readAttributes(nio, "unix:dev,ino,mode", LinkOption.NOFOLLOW_LINKS)
    } catch (_: NoSuchFileException) {
        throw LevelMoved(path)
    }
    if (fileTypeOfMode(attributes["mode"] as Int) != FileType.Directory) throw LevelMoved(path)
    return FolderPin(attributes.fileKey()) {}
}
