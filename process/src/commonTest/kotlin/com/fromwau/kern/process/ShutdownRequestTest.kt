package com.fromwau.kern.process

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Each request's signal number, name and exit code. */
class ShutdownRequestTest {
    @Test
    fun `every request maps back from its signal and exits with 128 plus its number`() {
        for (request in ShutdownRequest.entries) {
            assertEquals(request, requestForSignal(request.signal))
            assertEquals(128 + request.signal, request.exitCode)
        }
    }

    @Test
    fun `no request maps from another signal`() {
        assertNull(requestForSignal(9))
    }

    @Test
    fun `the exit codes are the shell ones`() {
        assertEquals(listOf(130, 143, 129), ShutdownRequest.entries.map { it.exitCode })
    }

    @Test
    fun `the signal names are the POSIX ones without the SIG prefix`() {
        assertEquals(listOf("INT", "TERM", "HUP"), ShutdownRequest.entries.map { it.signalName })
    }
}
