package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import kotlinx.io.files.Path

/** The errno a lookup of [path] just failed with as a [PathProbe.Denied], or null when it says nothing is there. */
internal fun deniedUnlessGone(path: Path): PathProbe.Denied? {
    val failure = errnoFailure(about = path)
    return if (failure.ioCause == SystemCause.NotFound) null else PathProbe.Denied(failure)
}

internal actual val kotlinxFollowsLinks: Boolean = true
