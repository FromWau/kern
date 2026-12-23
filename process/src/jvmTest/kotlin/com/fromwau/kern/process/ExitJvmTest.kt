package com.fromwau.kern.process

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import kotlin.test.Test
import kotlin.test.assertEquals

class ExitJvmTest {
    @Test
    fun `exit ends the JVM with the code as the system keeps it and runs nothing after it`() {
        val exit = Child.start("exit 300", awaitReady = false).finish()

        // Linux and macOS keep the low 8 bits of 300, Windows all 32.
        val kept = if (hostOs == HostOs.Windows) 300 else 44
        assertEquals(kept, exit.code, exit.toString())
        assertEquals(listOf("exiting"), exit.lines, exit.toString())
    }
}
