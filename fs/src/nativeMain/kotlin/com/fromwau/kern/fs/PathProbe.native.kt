package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun probePath(path: Path): PathProbe = probeByInfo { fileInfoAt(path) }
