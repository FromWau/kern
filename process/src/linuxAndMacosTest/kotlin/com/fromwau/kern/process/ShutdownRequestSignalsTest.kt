package com.fromwau.kern.process

import kotlin.test.Test
import kotlin.test.assertEquals
import platform.posix.SIGHUP
import platform.posix.SIGINT
import platform.posix.SIGTERM

/** Each request's signal number against the system's. */
class ShutdownRequestSignalsTest {
    @Test
    fun `each signal maps to its request`() {
        assertEquals(
            listOf(ShutdownRequest.Interrupt, ShutdownRequest.Terminate, ShutdownRequest.Hangup),
            listOf(SIGINT, SIGTERM, SIGHUP).map { requestForSignal(it) },
        )
    }
}
