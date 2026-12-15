package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun fileInfoAt(path: Path): FileInfo = FfmFiles.calls().infoAt(path, followLinks = true)

internal actual fun ownFileInfoAt(path: Path): FileInfo = FfmFiles.calls().infoAt(path, followLinks = false)

internal actual fun ownFileTypeAt(path: Path): FileType? {
    val calls = FfmFiles.calls()
    return notFoundAsNull { calls.infoAt(path, followLinks = false).type }
}
