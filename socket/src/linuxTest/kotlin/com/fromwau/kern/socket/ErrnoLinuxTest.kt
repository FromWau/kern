package com.fromwau.kern.socket

import platform.posix.EADDRINUSE
import platform.posix.EAGAIN
import platform.posix.ECONNREFUSED
import platform.posix.ECONNRESET
import platform.posix.EINTR
import platform.posix.ENAMETOOLONG
import platform.posix.ENOENT
import platform.posix.EPIPE
import kotlin.test.Test
import kotlin.test.assertEquals

class ErrnoLinuxTest {
    @Test
    fun `every errno the sockets judge by has the platform's number`() {
        val platform = mapOf(
            Errno.ENOENT to ENOENT,
            Errno.EINTR to EINTR,
            Errno.EAGAIN to EAGAIN,
            Errno.EPIPE to EPIPE,
            Errno.ENAMETOOLONG to ENAMETOOLONG,
            Errno.EADDRINUSE to EADDRINUSE,
            Errno.ECONNRESET to ECONNRESET,
            Errno.ECONNREFUSED to ECONNREFUSED,
        )
        assertEquals(Errno.entries.toSet(), platform.keys)
        platform.forEach { (errno, number) -> assertEquals(number, errno.number, errno.name) }
    }
}
