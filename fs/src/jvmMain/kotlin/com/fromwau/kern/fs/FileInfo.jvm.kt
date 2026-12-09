package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import kotlinx.io.files.Path

internal actual fun fileInfoAt(path: Path): FileInfo = FfmFiles.calls().infoAt(path, followLinks = true)

internal actual fun ownFileInfoAt(path: Path): FileInfo = FfmFiles.calls().infoAt(path, followLinks = false)

internal actual fun ownFileTypeAt(path: Path): FileType? {
    val calls = FfmFiles.calls()
    return try {
        calls.infoAt(path, followLinks = false).type
    } catch (e: OsCallFailure) {
        if (e.ioCause == SystemCause.NotFound) null else throw e
    }
}
