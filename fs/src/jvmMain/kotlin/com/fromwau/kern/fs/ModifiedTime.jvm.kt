package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import kotlin.time.Instant

internal actual fun writeLastModified(
    path: Path,
    time: Instant,
) {
    failureOf { failureOrNull(setModifiedTimeOf(path, time), about = path) }?.let { throw it }
}
