package com.fromwau.kern.fs

import kotlinx.io.files.Path

// One lookup that follows links, whose failure tells a denial from a missing path where kotlinx-io's null does not.
internal actual fun probePath(path: Path): PathProbe = probeByInfo { fileInfoAt(path) }
