package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path

/**
 * What a lookup found at a path: its [type], [FileType.Other] when the lookup could not name it, and a regular file's
 * [size], -1 for anything else.
 */
internal data class Found(val type: FileType, val size: Long)

/** What a direct lookup found at a path. */
internal sealed interface PathProbe {
    data class Present(val found: Found) : PathProbe

    /** Nothing is there, and the lookup had the access it needed to prove it. */
    data object Absent : PathProbe

    /** The path could not be looked up at all, for what [failure] says. */
    data class Denied(val failure: Throwable) : PathProbe
}

/**
 * Looks [path] up in one call of its own, following links, to tell a missing path from one that may not be looked up
 * and to see what is there at one moment.
 */
internal expect fun probePath(path: Path): PathProbe

/** What [lookup] of a path's info found: a failure for [SystemCause.NotFound] is absent, any other one denied. */
internal inline fun probeByInfo(lookup: () -> FileInfo): PathProbe = try {
    lookup().presentProbe()
} catch (e: OsCallFailure) {
    if (e.ioCause == SystemCause.NotFound) PathProbe.Absent else PathProbe.Denied(e)
}

/** [PathProbe.Present] for what this info describes. */
internal fun FileInfo.presentProbe(): PathProbe.Present = presentProbe(type, size)

/** [PathProbe.Present] for a [type] of entry, its [size] kept only for a regular file. */
internal fun presentProbe(
    type: FileType,
    size: Long,
): PathProbe.Present = PathProbe.Present(Found(type, if (type == FileType.Regular) size else -1L))

/** Whether something is at [path] once links are followed. */
internal fun followedExists(path: Path): Boolean = probePath(path) is PathProbe.Present
