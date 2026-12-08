package com.fromwau.kern.fs

import kotlinx.io.files.Path

internal actual fun openLevel(path: Path): Level = openDescriptorLevel(path)

internal actual fun holdFolder(path: Path): HeldFolder = holdDescriptorFolder(path)
