package com.fromwau.kern.host

import kotlin.test.Test
import kotlin.test.assertEquals

/** WASI preview1 numbers its errno by its own enum, in the order wasi_snapshot_preview1's typenames.witx lists it. */
class ErrnoWasiTest {
    @Test
    fun `each errno kern names holds the number the WASI preview1 enum gives it`() {
        val expected = mapOf(
            Errno.EPERM to 63,
            Errno.ENOENT to 44,
            Errno.EINTR to 27,
            Errno.EIO to 29,
            Errno.ENXIO to 60,
            Errno.E2BIG to 1,
            Errno.EBADF to 8,
            Errno.ECHILD to 12,
            Errno.EAGAIN to 6,
            Errno.ENOMEM to 48,
            Errno.EACCES to 2,
            Errno.EEXIST to 20,
            Errno.ENOTDIR to 54,
            Errno.EINVAL to 28,
            Errno.ENFILE to 41,
            Errno.EMFILE to 33,
            Errno.ETXTBSY to 74,
            Errno.EFBIG to 22,
            Errno.ENOSPC to 51,
            Errno.EROFS to 69,
            Errno.ELOOP to 32,
            Errno.ENOBUFS to 42,
            Errno.EDQUOT to 19,
            Errno.EPIPE to 64,
            Errno.ENAMETOOLONG to 37,
            Errno.EILSEQ to 25,
            Errno.EADDRINUSE to 3,
            Errno.ECONNRESET to 15,
            Errno.ECONNREFUSED to 14,
            Errno.ESRCH to 71,
            Errno.ENOEXEC to 45,
            Errno.EBUSY to 10,
            Errno.EISDIR to 31,
            Errno.ENOSYS to 52,
            Errno.ENOTSUP to 58,
            Errno.EXDEV to 75,
            Errno.EMLINK to 34,
            Errno.ENOTCAPABLE to 76,
        )
        assertEquals(expected, Errno.entries.associateWith { it.wasi })
    }
}
