package com.fromwau.kern.fs

import platform.posix.fsync

internal actual fun forceToDisk(descriptor: Int): Int = fsync(descriptor)
