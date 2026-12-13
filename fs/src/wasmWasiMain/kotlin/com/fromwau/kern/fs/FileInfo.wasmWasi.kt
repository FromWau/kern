package com.fromwau.kern.fs

import kotlinx.io.files.Path

internal actual fun fileInfoAt(path: Path): FileInfo = statAt(path, follow = true).toFileInfo()

internal actual fun ownFileInfoAt(path: Path): FileInfo = statAt(path, follow = false).toFileInfo()

internal actual fun ownFileTypeAt(path: Path): FileType? = notFoundAsNull { statAt(path, follow = false).fileType() }

internal actual fun probePath(path: Path): PathProbe = probeByInfo { fileInfoAt(path) }
