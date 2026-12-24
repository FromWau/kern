package com.fromwau.kern.process

import com.fromwau.kern.result.Err
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ProcessBrowserTest {
    @Test
    fun `a browser page has no process to end`() {
        val _ = assertFailsWith<UnsupportedOperationException> { exit(1) }
    }

    @Test
    fun `a browser has no process to signal`() {
        assertEquals(Err(ShutdownError.Unsupported), onShutdownRequest {})
        assertEquals(Err(ShutdownError.Unsupported), installShutdownStop(exitCode = null))
    }
}
