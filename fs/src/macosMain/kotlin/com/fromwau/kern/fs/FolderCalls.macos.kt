@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.fs.openat.kern_fs_openat
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.cName
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.memScoped

internal actual fun openAt(
    folder: Int,
    name: OsString,
    flags: Int,
    mode: Int,
): Int = memScoped {
    val cName = cName(name)
    retryingInterrupted { kern_fs_openat(folder, cName, flags, mode) }
}
