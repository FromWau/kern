package com.fromwau.kern.fs

import kotlinx.io.files.Path

internal actual fun probePath(path: Path): PathProbe = probePathByNio(path)
