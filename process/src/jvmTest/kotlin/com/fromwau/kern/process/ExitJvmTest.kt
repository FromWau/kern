package com.fromwau.kern.process

import kotlin.test.Test
import kotlin.test.assertEquals

class ExitJvmTest {
    @Test
    fun `exit ends the JVM with the code as the system keeps it and runs nothing after it`() {
        val exit = Child.start("exit 300", awaitReady = false).finish()

        // Linux keeps the low 8 bits of 300.
        assertEquals(44, exit.code, exit.toString())
        assertEquals(listOf("exiting"), exit.lines, exit.toString())
    }
}
