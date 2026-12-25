package com.fromwau.kern.fs

import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.EINTR
import platform.posix.EIO
import platform.posix.F_FULLFSYNC
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.fsync

// Apple's fsync leaves the data in the drive's own cache. Some file systems, such as SMB, know no F_FULLFSYNC; a failed
// write of the data must not turn into the success a second fsync may answer.
@OptIn(ExperimentalForeignApi::class)
internal actual fun forceToDisk(descriptor: Int): Int {
    val answer = fcntl(descriptor, F_FULLFSYNC)
    return if (answer != -1 || errno == EINTR || errno == EIO) answer else fsync(descriptor)
}
