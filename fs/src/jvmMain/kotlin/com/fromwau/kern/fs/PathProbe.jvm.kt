package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import kotlinx.io.files.FileMetadata
import kotlinx.io.files.Path

internal actual fun probePath(path: Path): PathProbe {
    val calls = try {
        FfmFiles.calls()
    } catch (e: NativeUnavailableFailure) {
        return PathProbe.Denied(e)
    }
    // Nothing can be at a name the file system's encoding cannot spell.
    if (path.toString().isUnencodablePath()) return PathProbe.Absent
    return try {
        val info = calls.infoAt(path, followLinks = true)
        val regular = info.type == FileType.Regular
        PathProbe.Present(
            FileMetadata(
                isRegularFile = regular,
                isDirectory = info.type == FileType.Directory,
                size = if (regular) info.size else -1L,
            ),
        )
    } catch (e: OsCallFailure) {
        if (e.ioCause == SystemCause.NotFound) PathProbe.Absent else PathProbe.Denied(e)
    }
}
