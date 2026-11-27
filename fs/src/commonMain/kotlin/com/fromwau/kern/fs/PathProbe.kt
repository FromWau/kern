package com.fromwau.kern.fs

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

/**
 * Why listing [path] failed or came back empty, asked of the platform directly, or null when nothing refuses it.
 * kotlinx-io's JVM and Android backend lists a directory it may not read as an empty one, and its native one fails
 * with only a message.
 */
internal expect fun listDenial(path: Path): PathProbe.Denied?
