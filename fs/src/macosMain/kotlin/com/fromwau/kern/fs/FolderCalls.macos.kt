@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.fs.openat.kern_fs_openat
import kotlinx.cinterop.ExperimentalForeignApi

internal actual fun openAt(
    folder: Int,
    name: String,
    flags: Int,
    mode: Int,
): Int = retryingInterrupted { kern_fs_openat(folder, name, flags, mode) }
