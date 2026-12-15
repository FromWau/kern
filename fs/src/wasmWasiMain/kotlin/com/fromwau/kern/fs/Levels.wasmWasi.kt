package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

// kern's held folders are built on POSIX openat, which WASI does not compile, so a folder being removed is reached by
// its path, as on Node.
internal actual fun holdFolder(path: Path): HeldFolder = holdFolderByPath(path)

// No folder is held open here, so a writer holds nothing, as on Node.
internal actual fun pinFolder(path: Path): FolderPin = FolderPin(key = null) {}

// kern's held folders are built on POSIX openat, which WASI does not compile, so a writer reaches each folder by its
// path, as on Node.
internal actual fun openLevel(path: Path): Level = openPathLevel(path)
