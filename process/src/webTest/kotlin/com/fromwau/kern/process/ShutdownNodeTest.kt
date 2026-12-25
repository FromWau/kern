package com.fromwau.kern.process

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import kotlin.test.Test
import kotlin.test.assertEquals

class ShutdownNodeTest {
    // Installs into the Node process running the tests: Ctrl-C still ends it, by SIGINT.
    @Test
    fun aSecondInstallIsAlreadyInstalled() {
        assertEquals(Ok(Unit), onShutdownRequest {})
        assertEquals(Err(ShutdownError.AlreadyInstalled), onShutdownRequest {})
    }

    @Test
    fun `Ctrl-Break is Interrupt on Windows as Ctrl-C is`() = assertEquals(
        listOf(listOf("SIGINT", "SIGBREAK"), listOf("SIGINT"), listOf("SIGTERM")),
        listOf(
            ShutdownRequest.Interrupt.nodeSignals(HostOs.Windows),
            ShutdownRequest.Interrupt.nodeSignals(HostOs.Linux),
            ShutdownRequest.Terminate.nodeSignals(HostOs.Windows),
        ),
    )
}
