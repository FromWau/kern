@file:OptIn(ExperimentalForeignApi::class, InternalKernApi::class)

package com.fromwau.kern.fs.test

import com.fromwau.kern.path.Path
import com.fromwau.kern.path.cPath
import com.fromwau.kern.text.InternalKernApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import platform.posix.mkfifo

internal actual fun makeFifo(
    path: Path,
    mode: Int,
): Int = memScoped { mkfifo(cPath(path), mode.convert()) }
