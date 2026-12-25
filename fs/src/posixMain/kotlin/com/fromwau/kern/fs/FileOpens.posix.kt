package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun openFileSource(
    path: Path,
    followLinks: Boolean,
    streams: Boolean,
): FileSource = Opening(NativeCalls, path, followLinks = followLinks).openSource(streams)

internal actual fun openFileSink(
    path: Path,
    append: Boolean,
    permissions: Int?,
    followLinks: Boolean,
    newMode: Int,
): FileSink = Opening(NativeCalls, path, followLinks = followLinks).openSink(append, permissions, newMode)

internal actual fun createHeldFile(
    path: Path,
    permissions: Int?,
    newMode: Int,
): HeldFile = Opening(NativeCalls, path).createHeldFile(permissions, newMode)

internal actual fun checkWritable(path: Path) = Opening(NativeCalls, path).checkWritable()

internal actual fun renameOver(
    from: Path,
    to: Path,
) {
    val renamed = NativeCalls.renameAt(WORKING_DIRECTORY, from.toOsString(), WORKING_DIRECTORY, to.toOsString())
    NativeCalls.failureOrNull(renamed, about = from)?.let { throw it }
}
