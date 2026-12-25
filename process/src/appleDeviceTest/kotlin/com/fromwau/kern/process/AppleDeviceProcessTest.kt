@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.process

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.assertSuccess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.cstr
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import platform.posix.EPIPE
import platform.posix.close
import platform.posix.errno
import platform.posix.pipe
import platform.posix.write

class AppleDeviceProcessTest {
    @Test
    fun `no shutdown request reaches an app`() {
        assertEquals(Err(ShutdownError.Unsupported), onShutdownRequest {})
        assertEquals(Err(ShutdownError.Unsupported), stopOnShutdownRequest())
    }

    @Test
    fun `after the call a write to a closed pipe fails with EPIPE and the app goes on`() = memScoped {
        handleWriteSignals().assertSuccess()
        val ends = allocArray<IntVar>(2)
        assertEquals(0, pipe(ends))
        assertEquals(0, close(ends[0]))

        val written = write(ends[1], "x".cstr.ptr, 1.convert())
        val failure = errno
        close(ends[1])

        assertEquals(-1L, written.convert<Long>())
        assertEquals(EPIPE, failure)
    }
}
