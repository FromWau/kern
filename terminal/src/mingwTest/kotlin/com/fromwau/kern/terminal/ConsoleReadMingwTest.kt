package com.fromwau.kern.terminal

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import platform.windows.ERROR_ACCESS_DENIED
import platform.windows.ERROR_INVALID_HANDLE
import platform.windows.ERROR_OPERATION_ABORTED
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ConsoleReadMingwTest {
    @Test
    fun `a read Ctrl-C cut short is read again and not the end of input`() {
        assertNull(consoleRead(succeeded = true, count = 0, lastError = ERROR_OPERATION_ABORTED.toUInt()))
    }

    @Test
    fun `a read of no characters with no error is the end of input`() {
        assertEquals(Ok(0), consoleRead(succeeded = true, count = 0, lastError = 0u))
    }

    @Test
    fun `a read that gave characters answers them whatever error is left`() {
        assertEquals(Ok(3), consoleRead(succeeded = true, count = 3, lastError = ERROR_OPERATION_ABORTED.toUInt()))
    }

    @Test
    fun `a refused read on a closed handle is Unavailable and any other code keeps its cause`() {
        assertEquals(Err(ReadError.Unavailable), consoleRead(false, 0, ERROR_INVALID_HANDLE.toUInt()))
        assertEquals(
            Err(ReadError.Refused(SystemCause.Denied, ERROR_ACCESS_DENIED)),
            consoleRead(false, 0, ERROR_ACCESS_DENIED.toUInt()),
        )
    }
}
