@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.test.support.interrupts.kern_test_start_interrupting
import com.fromwau.kern.test.support.runShell
import com.fromwau.kern.test.support.shellQuoted
import com.fromwau.kern.test.support.thisTestBinary
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.F_GETFL
import platform.posix.F_SETFL
import platform.posix.O_NONBLOCK
import platform.posix.dup2
import platform.posix.fcntl
import platform.posix.getenv
import platform.posix.pipe
import platform.posix.write

private const val CHILD = "KERN_FS_STANDARD_ERROR_CHILD"
private const val EXIT_CODE = 3
private const val SIGNAL_INTERVAL_NANOS = 100_000_000L

/** Longer than a pipe holds. */
private val LONG_TEXT = "a line of a trace\n".repeat(10_000)

/** Each test runs in a process of its own, which starts no other: with [CHILD] set it only prints and exits. */
class StandardErrorLinuxTest {
    @Test
    fun `a warning to a standard error nobody reads is dropped and the program ends`() {
        runAsChild()

        assertEquals(EXIT_CODE, runShell("${child("stuck")} > /dev/null", limit = 10.seconds).code)
    }

    @Test
    fun `signals that keep arriving do not prolong the wait for a standard error nobody reads`() {
        runAsChild()

        assertEquals(EXIT_CODE, runShell("${child("interrupted")} > /dev/null", limit = 10.seconds).code)
    }

    @Test
    fun `a warning longer than a pipe holds arrives whole`() {
        runAsChild()

        val exit = runShell("${child("read")} 2>&1 > /dev/null", limit = 10.seconds)

        assertEquals(EXIT_CODE, exit.code)
        assertEquals("$LONG_TEXT\n", exit.output)
    }

    private fun child(mode: String): String =
        "$CHILD=$mode exec ${thisTestBinary().shellQuoted()} --ktest_filter='*StandardErrorLinuxTest*'"

    private fun runAsChild() {
        val mode = getenv(CHILD)?.toKString() ?: return
        if (mode != "read") fillStandardError()
        if (mode == "interrupted") check(kern_test_start_interrupting(SIGNAL_INTERVAL_NANOS) == 0)
        printToStandardError(LONG_TEXT)
        exitProcess(EXIT_CODE)
    }

    /** Puts a full pipe on standard error, whose reading end stays open in this process and is never read. */
    private fun fillStandardError() = memScoped {
        val ends = allocArray<IntVar>(2)
        check(pipe(ends) == 0 && dup2(ends[1], 2) == 2)
        val flags = fcntl(2, F_GETFL)
        check(fcntl(2, F_SETFL, flags or O_NONBLOCK) == 0)
        ByteArray(4096).usePinned { page ->
            while (write(2, page.addressOf(0), 4096.convert()) > 0) continue
        }
        check(fcntl(2, F_SETFL, flags) == 0)
    }
}
