package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun openWalkFolder(real: Path): WalkHold = WalkHold.ByPath

internal actual fun openLookupFolder(path: Path): LookupFolder? = null
