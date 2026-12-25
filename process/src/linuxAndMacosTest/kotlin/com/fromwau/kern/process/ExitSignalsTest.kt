package com.fromwau.kern.process

import kotlin.test.Test
import kotlin.test.assertEquals

class ExitSignalsTest {
    @Test
    fun `exit ends the process with the code as the system keeps it and runs nothing after it`() {
        val exit = NativeChild.start("exit 300", awaitReady = false).finish()

        // Linux and macOS keep the low 8 bits of 300.
        assertEquals(44, exit.code, exit.toString())
        assertEquals(listOf("exiting"), exit.lines, exit.toString())
    }
}
