package com.fromwau.kern.process

import kotlin.test.Test
import kotlin.test.assertEquals
import platform.posix.SIGHUP
import platform.posix.SIGINT
import platform.posix.SIGTERM

/** Each request's signal number against the system's, and its exit code. */
class ShutdownRequestLinuxTest {
    @Test
    fun `each signal maps to its request`() {
        assertEquals(
            listOf(ShutdownRequest.Interrupt, ShutdownRequest.Terminate, ShutdownRequest.Hangup),
            listOf(SIGINT, SIGTERM, SIGHUP).map { requestFor(it) },
        )
    }

    @Test
    fun `every request maps back from its signal and exits with 128 plus its number`() {
        for (request in ShutdownRequest.entries) {
            assertEquals(request, requestFor(request.signal))
            assertEquals(128 + request.signal, request.exitCode)
        }
    }

    @Test
    fun `the exit codes are the shell's`() {
        assertEquals(listOf(130, 143, 129), ShutdownRequest.entries.map { it.exitCode })
    }
}
