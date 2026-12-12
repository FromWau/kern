package com.fromwau.kern.fs

import kotlinx.io.files.Path

internal actual fun openWalkFolder(real: Path): WalkHold = WalkHold.ByPath
