package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun unsupportedHere(path: Path): FileError.Unsupported? =
    FfmFiles.unavailable?.let { FileError.Unsupported(path, it) }

// The lock is taken as every other call is made, so unsupportedHere answers for it too.
internal actual fun lockUnsupportedHere(path: Path): FileError.Unsupported? = null
