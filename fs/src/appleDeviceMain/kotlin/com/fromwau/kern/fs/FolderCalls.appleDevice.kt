@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.cName
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.memScoped
import platform.posix.openat

internal actual fun openAt(
    folder: Int,
    name: OsString,
    flags: Int,
    mode: Int,
): Int = memScoped {
    val cName = cName(name)
    retryingInterrupted { openat(folder, cName, flags, mode) }
}
