package com.fromwau.kern.fs

import kotlinx.io.files.Path
import platform.posix.ENOENT
import platform.posix.ENOTDIR
import platform.posix.errno

/** The errno a lookup of [path] just failed with as a [PathProbe.Denied], or null when it says nothing is there. */
internal fun deniedUnlessGone(path: Path): PathProbe.Denied? = when (errno) {
    // ENOTDIR is a path running through a file: it resolves to nothing, and never can while that file is there,
    // which is absence rather than a refusal.
    ENOENT, ENOTDIR -> null
    else -> PathProbe.Denied(errnoFailure(about = path))
}

internal actual val kotlinxFollowsLinks: Boolean = true
