package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.cName
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.memScoped
import platform.linux.SYS_renameat2
import platform.posix.errno
import platform.posix.syscall

// The headers Kotlin/Native builds against predate glibc's renameat2 wrapper, so the system call is made directly.
@OptIn(ExperimentalForeignApi::class)
internal actual fun renameExclusiveAt(
    folder: Int,
    from: OsString,
    to: OsString,
): Int = memScoped {
    val renamed = syscall(
        SYS_renameat2.toLong(),
        folder.toLong(),
        cName(from),
        folder.toLong(),
        cName(to),
        RENAME_NOREPLACE,
    )
    if (renamed == 0L) 0 else errno
}

// renameat2 answers EINVAL for a flag the file system does not take.
internal actual val renameFlagRefusal: Errno? = Errno.EINVAL

private const val RENAME_NOREPLACE = 1L
