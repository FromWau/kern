package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import kotlinx.io.files.FileMetadata
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

/** What a direct lookup found at a path. */
internal sealed interface PathProbe {
    data class Present(val metadata: FileMetadata) : PathProbe

    /** Nothing is there, and the lookup had the access it needed to prove it. */
    data object Absent : PathProbe

    /** The path could not be looked up at all, for what [failure] says. */
    data class Denied(val failure: Throwable) : PathProbe
}

/**
 * Looks [path] up in one call of its own, to tell a missing path from one that may not be looked up and to see what
 * is there at one moment, where kotlinx-io's answer does neither.
 */
internal expect fun probePath(path: Path): PathProbe

/** What [lookup] of a path's info found: a failure for [SystemCause.NotFound] is absent, any other one denied. */
internal inline fun probeByInfo(lookup: () -> FileInfo): PathProbe = try {
    lookup().presentProbe()
} catch (e: OsCallFailure) {
    if (e.ioCause == SystemCause.NotFound) PathProbe.Absent else PathProbe.Denied(e)
}

/** [PathProbe.Present] for what this info describes. */
internal fun FileInfo.presentProbe(): PathProbe.Present =
    presentProbe(isRegularFile = type == FileType.Regular, isDirectory = type == FileType.Directory, size)

/** [PathProbe.Present] for a regular file, a folder or neither, its [size] kept only for a regular file. */
internal fun presentProbe(
    isRegularFile: Boolean,
    isDirectory: Boolean,
    size: Long,
): PathProbe.Present = PathProbe.Present(FileMetadata(isRegularFile, isDirectory, if (isRegularFile) size else -1L))

/** What is at [path] once links are followed, or null when nothing is there or it may not be looked up. */
internal fun followedMetadataOrNull(path: Path): FileMetadata? = if (kotlinxFollowsLinks) {
    // kotlinx-io answers null both for a missing path and for one it may not look at, and on Linux throws for every
    // errno but ENOENT. Neither says which, so anything but a straight answer goes to the probe.
    try {
        SystemFileSystem.metadataOrNull(path)
    } catch (_: Exception) {
        null
    }
} else {
    (probePath(path) as? PathProbe.Present)?.metadata
}

/** Whether something is at [path] once links are followed. */
internal fun followedExists(path: Path): Boolean =
    if (kotlinxFollowsLinks) SystemFileSystem.exists(path) else probePath(path) is PathProbe.Present

/** Whether kotlinx-io's lookups follow links: not on Windows native, where they go through the C runtime's stat. */
internal expect val kotlinxFollowsLinks: Boolean
