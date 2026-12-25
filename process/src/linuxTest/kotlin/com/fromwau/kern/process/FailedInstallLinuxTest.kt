package com.fromwau.kern.process

import kotlin.test.Test
import kotlin.test.assertEquals
import platform.posix.EINVAL
import platform.posix.SIGINT
import platform.posix.SIGTERM

/** Installs whose sigaction fails, which takes glibc's own to be replaced in the child. */
class FailedInstallLinuxTest {
    @Test
    fun anInterruptDuringAFailedInstallRunsNoHandler() {
        val exit = start("failed install with an interrupt", awaitReady = false).finish()

        assertEquals(listOf("System(code=$EINVAL)", "main returned"), exit.lines, exit.toString())
        assertEquals(0, exit.code, exit.toString())
    }

    @Test
    fun anInstallAfterAFailedOneThatSawAnInterruptHandlesItsFirstRequest() {
        val child = start("failed install with an interrupt, then handle")
        child.signal(SIGINT)

        val exit = child.finish()
        assertEquals("handled Interrupt", exit.lines.last(), exit.toString())
        assertEquals(-SIGINT, exit.code, exit.toString())
    }

    @Test
    fun aHandlerStillWritingWhenAFailedInstallRollsBackWritesNothingIntoAFileOpenedMeanwhile() {
        val exit = start("failed install with a late handler", awaitReady = false).finish()

        val expected = listOf("System(code=$EINVAL)", "held a write: true, stray bytes: 0", "main returned")
        assertEquals(expected, exit.lines, exit.toString())
        assertEquals(0, exit.code, exit.toString())
    }

    @Test
    fun anInstallAfterAFailedOneWithALateHandlerHandlesItsOwnFirstRequest() {
        val child = start("failed install with a late handler, then handle")
        child.signal(SIGTERM)

        val exit = child.finish()
        assertEquals("handled Terminate", exit.lines.last(), exit.toString())
        assertEquals(-SIGTERM, exit.code, exit.toString())
    }

    private fun start(mode: String, awaitReady: Boolean = true): NativeChild =
        NativeChild.start(mode, awaitReady = awaitReady, programVariable = "KERN_PROCESS_FAILED_INSTALL_CHILD")
}
