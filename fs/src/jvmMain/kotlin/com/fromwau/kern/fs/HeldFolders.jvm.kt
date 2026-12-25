package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun openLevel(path: Path): Level = FfmFiles.calls().posix.openLevel(path)

internal actual fun holdFolder(path: Path): HeldFolder = FfmFiles.calls().posix.holdFolder(path)

internal actual fun pinFolder(path: Path): FolderPin = FfmFiles.calls().posix.pinFolder(path)
