@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs.test

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import kotlinx.io.files.Path
import platform.posix.mkfifo

internal actual fun makeFifo(
    path: Path,
    mode: Int,
): Int = mkfifo(path.toString(), mode.convert())
