@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.exec

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.runShell
import com.fromwau.kern.test.support.shellQuoted
import com.fromwau.kern.test.support.thisTestBinary
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.addressOf
import platform.posix.F_GETFD
import platform.posix.fcntl
import platform.posix.getenv
import platform.posix.write
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class ClosedStandardStreamTest {
    @Test
    fun `an inherited stdout this process has closed is dev null in the child`() {
        if (getenv(INNER) != null) return
        val run = runInner(closed = 1, redirects = "2>&1 1>&-")

        assertTrue(run.lines().any { it == "child fd 1: /dev/null" }, run)
    }

    @Test
    fun `an inherited stderr this process has closed is dev null in the child`() {
        if (getenv(INNER) != null) return
        val run = runInner(closed = 2, redirects = "2>&-")

        assertTrue(run.lines().any { it == "child fd 2: /dev/null" }, run)
    }

    @Test
    fun `inner run with a standard stream closed`() {
        val closed = getenv(INNER)?.let { memScoped { it.readBytes(1).decodeToString() } }?.toIntOrNull() ?: return
        val open = 3 - closed
        if (fcntl(closed, F_GETFD) != -1) return report(open, "fd $closed is open in the inner run")
        // Stdin.Bytes opens a pipe, which would take the lowest free number, the closed one, if it came first.
        val readlink = Command(
            listOf("/bin/sh", "-c", "exec 3>&$closed && readlink /proc/self/fd/3 >&$open"),
            stdin = Stdin.Bytes(byteArrayOf(1)),
            stdout = if (closed == 1) Output.Inherit else Output.Pipe,
            stderr = if (closed == 2) Output.Inherit else Output.Pipe,
        )
        when (val started = SystemStarter.start(readlink)) {
            is Ok -> {
                val events = started.value.drain()
                val stream = if (open == 1) ChildStream.Stdout else ChildStream.Stderr
                report(open, "child fd $closed: ${events.text(stream).trim()}")
            }
            is Err -> report(open, "start: ${started.error}")
        }
    }

    private fun runInner(closed: Int, redirects: String): String {
        val exit = runShell(
            "$INNER=$closed exec ${thisTestBinary().shellQuoted()} --ktest_filter='*ClosedStandardStreamTest.inner*' $redirects",
            60.seconds,
        )
        assertEquals(0, exit.code, exit.output)
        return exit.output
    }

    private fun report(fd: Int, line: String) {
        val bytes = "$line\n".encodeToByteArray()
        bytes.usePinned { val _ = write(fd, it.addressOf(0), bytes.size.toULong()) }
    }

    private companion object {
        const val INNER = "KERN_EXEC_CLOSED_FD"
    }
}
