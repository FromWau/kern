@file:OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)

package com.fromwau.kern.env

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.EINTR
import platform.posix.O_CLOEXEC
import platform.posix.O_RDONLY
import platform.posix.close
import platform.posix.errno
import platform.posix.open
import platform.posix.read

// In posixMain for Linux and Android native, which share no narrower set; Apple has no /proc and asks Foundation.

/** The program's arguments as Linux keeps them in `/proc/self/cmdline`, without its name. */
internal fun procCmdlineArguments(): Result<List<OsString>, ArgumentsError> {
    val file = open("/proc/self/cmdline", O_RDONLY or O_CLOEXEC)
    if (file < 0) return Err(refusalOf(errno))
    try {
        var block = ByteArray(CHUNK)
        var size = 0
        while (true) {
            if (size == block.size) block = block.copyOf(block.size * 2)
            val got = block.usePinned { read(file, it.addressOf(size), (block.size - size).convert()) }.toInt()
            when {
                got > 0 -> size += got
                got == 0 -> return Ok(argumentsOf(block.copyOf(size)))
                errno != EINTR -> return Err(refusalOf(errno))
            }
        }
    } finally {
        close(file)
    }
}

private const val CHUNK = 4096

private fun refusalOf(errno: Int): ArgumentsError = ArgumentsError.Refused(SystemCause.ofErrno(errno), errno)
