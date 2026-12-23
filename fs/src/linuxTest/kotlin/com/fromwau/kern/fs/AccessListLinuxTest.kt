@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.cstr
import kotlinx.cinterop.usePinned
import platform.linux.SYS_setxattr
import platform.posix.syscall

class AccessListLinuxTest : AccessListContract() {
    override fun setAttribute(
        path: Path,
        name: String,
        value: ByteArray,
    ): Boolean = value.usePinned { bytes ->
        val size = value.size.toLong()
        syscall(SYS_setxattr.toLong(), path.toString().cstr, name.cstr, bytes.addressOf(0), size, 0L) == 0L
    }
}
