package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun openFileSource(
    path: Path,
    followLinks: Boolean,
    streams: Boolean,
): FileSource = Opening(FfmFiles.calls().posix, path, followLinks = followLinks).openSource(streams)

internal actual fun openFileSink(
    path: Path,
    append: Boolean,
    permissions: Int?,
    followLinks: Boolean,
    newMode: Int,
): FileSink = Opening(FfmFiles.calls().posix, path, followLinks = followLinks).openSink(append, permissions, newMode)

internal actual fun createHeldFile(
    path: Path,
    permissions: Int?,
    newMode: Int,
): HeldFile = Opening(FfmFiles.calls().posix, path).createHeldFile(permissions, newMode)

internal actual fun checkWritable(path: Path) = Opening(FfmFiles.calls().posix, path).checkWritable()

internal actual fun renameOver(
    from: Path,
    to: Path,
) {
    FfmFiles.calls().posix.rename(from, to)?.let { throw it }
}
