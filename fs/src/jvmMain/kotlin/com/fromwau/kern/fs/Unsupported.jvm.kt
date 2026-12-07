package com.fromwau.kern.fs

import kotlinx.io.files.Path

internal actual fun unsupportedHere(path: Path): FileError.Unsupported? =
    FfmFiles.unavailable?.let { FileError.Unsupported(path, it) }
