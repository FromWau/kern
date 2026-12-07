package com.fromwau.kern.fs

import kotlinx.io.files.Path

// Native code and Android call the C library directly, which is always there.
internal actual fun unsupportedHere(path: Path): FileError.Unsupported? = null
