package com.fromwau.kern.host

import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.E2BIG
import platform.posix.EACCES
import platform.posix.EADDRINUSE
import platform.posix.EAGAIN
import platform.posix.EBADF
import platform.posix.ECHILD
import platform.posix.ECONNREFUSED
import platform.posix.ECONNRESET
import platform.posix.EBUSY
import platform.posix.EDQUOT
import platform.posix.EEXIST
import platform.posix.EFBIG
import platform.posix.EILSEQ
import platform.posix.EINTR
import platform.posix.EINVAL
import platform.posix.EIO
import platform.posix.EISDIR
import platform.posix.ELOOP
import platform.posix.EMFILE
import platform.posix.EMLINK
import platform.posix.ENAMETOOLONG
import platform.posix.ENFILE
import platform.posix.ENOBUFS
import platform.posix.ENOENT
import platform.posix.ENOEXEC
import platform.posix.ENOMEM
import platform.posix.ENOSPC
import platform.posix.ENOSYS
import platform.posix.ENOTDIR
import platform.posix.ENOTSUP
import platform.posix.ENXIO
import platform.posix.EPERM
import platform.posix.EPIPE
import platform.posix.EROFS
import platform.posix.ESRCH
import platform.posix.ETXTBSY
import platform.posix.EXDEV
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalForeignApi::class)
class ErrnoLinuxTest {
    @Test
    fun `the Linux numbers kern holds are the system's own`() {
        val system = mapOf(
            Errno.EPERM to EPERM, Errno.ENOENT to ENOENT, Errno.EINTR to EINTR, Errno.EIO to EIO,
            Errno.E2BIG to E2BIG, Errno.EBADF to EBADF, Errno.ECHILD to ECHILD, Errno.EAGAIN to EAGAIN,
            Errno.ENOMEM to ENOMEM, Errno.EACCES to EACCES, Errno.EEXIST to EEXIST, Errno.EINVAL to EINVAL,
            Errno.ENFILE to ENFILE, Errno.EMFILE to EMFILE, Errno.ETXTBSY to ETXTBSY, Errno.EFBIG to EFBIG,
            Errno.ENOSPC to ENOSPC, Errno.EROFS to EROFS, Errno.ELOOP to ELOOP, Errno.ENOBUFS to ENOBUFS,
            Errno.EDQUOT to EDQUOT, Errno.ENXIO to ENXIO, Errno.ENOTDIR to ENOTDIR, Errno.EPIPE to EPIPE,
            Errno.ENAMETOOLONG to ENAMETOOLONG, Errno.EILSEQ to EILSEQ, Errno.EADDRINUSE to EADDRINUSE,
            Errno.ECONNRESET to ECONNRESET, Errno.ECONNREFUSED to ECONNREFUSED, Errno.EBUSY to EBUSY,
            Errno.EDQUOT to EDQUOT, Errno.ENXIO to ENXIO, Errno.ENOTDIR to ENOTDIR, Errno.ESRCH to ESRCH,
            Errno.ENOEXEC to ENOEXEC, Errno.EPIPE to EPIPE, Errno.ECONNRESET to ECONNRESET,
            Errno.EISDIR to EISDIR, Errno.ENOSYS to ENOSYS, Errno.ENOTSUP to ENOTSUP, Errno.EXDEV to EXDEV,
            Errno.EMLINK to EMLINK,
        )
        assertEquals(Errno.entries.filter { it.linux != null }.toSet(), system.keys)
        system.forEach { (val name = key, val value) -> assertEquals(value, name.linux, "$name") }
    }
}
