package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

// Native code and Android call the C library directly, which is always there.
internal actual fun unsupportedHere(path: Path): FileError.Unsupported? = null

// The lock is taken as every other call is made, so unsupportedHere answers for it too.
internal actual fun lockUnsupportedHere(path: Path): FileError.Unsupported? = null
