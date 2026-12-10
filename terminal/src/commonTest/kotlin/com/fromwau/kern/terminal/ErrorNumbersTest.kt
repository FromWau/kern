package com.fromwau.kern.terminal

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import kotlin.test.Test
import kotlin.test.assertEquals

class ErrorNumbersTest {
    @Test
    fun `a read refused with EISDIR is IsADirectory and with EBADF Unavailable`() {
        assertEquals(ReadError.IsADirectory, readErrorOf(Errno.EISDIR, 21))
        assertEquals(ReadError.Unavailable, readErrorOf(Errno.EBADF, 9))
    }

    @Test
    fun `any other read refusal is Refused with the cause of the errno and its number`() {
        assertEquals(ReadError.Refused(SystemCause.InputOutput, 5), readErrorOf(Errno.EIO, 5))
        assertEquals(ReadError.Refused(SystemCause.Other, 1234), readErrorOf(null, 1234))
    }

    @Test
    fun `a read failure with no number is Unknown`() {
        assertEquals(ReadError.Unknown(), readErrorOf(null, null))
    }

    @Test
    fun `a write to a closed pipe is BrokenPipe whatever its number`() {
        assertEquals(
            WriteError.BrokenPipe(Stream.Err),
            writeErrorOf(Stream.Err, SystemCause.Other, 32, closedPipe = true),
        )
    }

    @Test
    fun `a write refused with a number is Refused and one without is Unknown`() {
        assertEquals(
            WriteError.Refused(Stream.Out, SystemCause.NoSpace, 28),
            writeErrorOf(Stream.Out, SystemCause.NoSpace, 28, closedPipe = false),
        )
        assertEquals(
            WriteError.Unknown(Stream.Out),
            writeErrorOf(Stream.Out, SystemCause.Other, null, closedPipe = false),
        )
    }
}
