package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import kotlinx.io.files.FileMetadata
import kotlinx.io.files.Path

// One lookup that follows links, whose failure tells a denial from a missing path where kotlinx-io's null does not.
internal actual fun probePath(path: Path): PathProbe = try {
    val info = fileInfoAt(path)
    PathProbe.Present(
        FileMetadata(
            isRegularFile = info.type == FileType.Regular,
            isDirectory = info.type == FileType.Directory,
            size = if (info.type == FileType.Regular) info.size else -1L,
        ),
    )
} catch (e: OsCallFailure) {
    if (e.ioCause == SystemCause.NotFound) PathProbe.Absent else PathProbe.Denied(e)
}
