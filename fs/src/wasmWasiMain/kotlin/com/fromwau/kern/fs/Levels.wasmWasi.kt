package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

// kern's held folders are built on POSIX openat, which WASI does not compile, so a folder being removed is reached by
// its path.
internal actual fun holdFolder(path: Path): HeldFolder = holdFolderByPath(path)

internal actual fun pinFolder(path: Path): FolderPin {
    val fd = try {
        openAt(path, OpenFlag.DIRECTORY.bit, Right.FOLDER, fdflags = 0, follow = false)
    } catch (e: OsCallFailure) {
        throw if (e.errno?.meansFolderMoved() == true) LevelMoved(path) else e
    }
    val key = try {
        statOf(fd, path).fileKey()
    } catch (e: Exception) {
        closeQuietly(fd)
        throw e
    }
    return FolderPin(key) { closeQuietly(fd) }
}

// kern's held folders are built on POSIX openat, which WASI does not compile, so a writer reaches each folder by its
// path, as on Node.
internal actual fun openLevel(path: Path): Level = openPathLevel(path)
