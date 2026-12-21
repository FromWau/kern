package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

// kern's held folders are built on POSIX openat, which WASI does not compile, so a folder being removed is reached by
// its path.
internal actual fun holdFolder(path: Path): HeldFolder = holdFolderByPath(path)

// WASI cannot tell a Windows host, where a held folder could be neither renamed nor removed, so it holds none, as
// Windows does, and every host answers a moved root alike.
internal actual fun pinFolder(path: Path): FolderPin = FolderPin(key = null) {}

// kern's held folders are built on POSIX openat, which WASI does not compile, so a writer reaches each folder by its
// path, as on Node.
internal actual fun openLevel(path: Path): Level = openPathLevel(path)
