package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun fileInfoAt(path: Path): FileInfo = NativeCalls.infoAt(path, followLinks = true)

internal actual fun ownFileInfoAt(path: Path): FileInfo = NativeCalls.infoAt(path, followLinks = false)

internal actual fun ownFileTypeAt(path: Path): FileType? =
    notFoundAsNull { NativeCalls.statusOf(path, followLinks = false).type }
