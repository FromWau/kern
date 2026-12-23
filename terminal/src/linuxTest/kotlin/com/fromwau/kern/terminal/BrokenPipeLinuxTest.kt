@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.terminal

import com.fromwau.kern.test.support.runShell
import com.fromwau.kern.test.support.shellQuoted
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.posix.SIGPIPE
import platform.posix.getenv

class BrokenPipeLinuxTest {
    @Test
    fun `with SIGPIPE at its default a write to a closed pipe ends the process by signal 13 before any answer`() {
        val exit = runPipeChild("SIGPIPE default")

        assertEquals(PipeChildExit(code = -SIGPIPE, stderr = ""), exit)
    }

    @Test
    fun `with SIGPIPE ignored a write to a closed pipe answers BrokenPipe`() {
        val exit = runPipeChild("SIGPIPE ignored")

        assertEquals(PipeChildExit(code = 0, stderr = "Error(error=BrokenPipe(stream=Out))\n"), exit)
    }

    @Test
    fun `the first line of an input that never ends comes and the program ends as head -n 1 does`() {
        val exit = runPipeChild("first line", input = "yes")

        assertEquals(PipeChildExit(code = 0, stderr = "Success(value=y)\n"), exit)
    }

    @Test
    fun `what one terminal read past its line reaches the next terminal's read`() {
        val exit = runPipeChild("first line then the rest", input = "printf 'a\\nb\\nc\\n'")

        assertEquals(PipeChildExit(code = 0, stderr = "Success(value=a) Success(value=b\nc\n)\n"), exit)
    }

    @Test
    fun `find -print0 output read as NUL records comes name by name with its exact bytes`() {
        val exit = runPipeChild("nul records", input = "printf 'a b\\000caf\\351\\000new\\nline\\000\\000last'")

        assertEquals(
            PipeChildExit(
                code = 0,
                stderr = "[Success(value=a b), Success(value=caf\\xE9), Success(value=new\nline), Success(value=), " +
                    "Success(value=last)]\n",
            ),
            exit,
        )
    }

    @Test
    fun `bytes written through out reach standard output exactly as given`() {
        val program = getenv("KERN_TERMINAL_PIPE_CHILD")?.toKString() ?: fail("KERN_TERMINAL_PIPE_CHILD is not set")

        val exit = runShell("${program.shellQuoted()} 'raw bytes' | od -An -v -tx1", limit = 30.seconds)

        assertEquals(0, exit.code)
        assertEquals("63 61 66 e9 00 63 61 66 e9 00".split(" "), exit.output.trim().split(Regex("\\s+")))
    }

    @Test
    fun `records written back with their separator copy the input byte for byte as head -z does`() {
        val program = getenv("KERN_TERMINAL_PIPE_CHILD")?.toKString() ?: fail("KERN_TERMINAL_PIPE_CHILD is not set")
        val copier = "${program.shellQuoted()} 'copy records'"
        // head has -z from coreutils 8.25 on; amazonlinux:2 has 8.22, so there only the bytes are checked.
        val headHasZ = runShell("head -z < /dev/null", limit = 30.seconds).code == 0
        val headZBytes = mapOf(
            "printf 'a\\000b'" to "61 00 62",
            "printf 'a\\000b\\000'" to "61 00 62 00",
        )
        for ((val input = key, val bytes = value) in headZBytes) {
            val copied = runShell("$input | $copier | od -An -v -tx1", limit = 30.seconds)

            assertEquals(0, copied.code, copied.output)
            assertEquals(bytes.split(" "), copied.output.trim().split(Regex("\\s+")), input)
            if (headHasZ) {
                val headZ = runShell("$input | head -z | od -An -v -tx1", limit = 30.seconds)
                assertEquals(headZ.output, copied.output, input)
            }
        }
    }

    @Test
    fun `a write stuck in a pipe nobody reads does not keep the program from ending`() {
        val program = getenv("KERN_TERMINAL_PIPE_CHILD")?.toKString() ?: fail("KERN_TERMINAL_PIPE_CHILD is not set")

        for (stream in Stream.entries) {
            for ((val end = key, val code = value) in mapOf(BY_RETURN to 0, BY_EXIT to STUCK_EXIT_CODE)) {
                val exit = runShell("exec ${program.shellQuoted()} $stream $end", limit = 5.seconds)

                assertEquals(code, exit.code, "$stream, $end")
            }
        }
    }

    private data class PipeChildExit(val code: Int, val stderr: String)

    /**
     * Runs the pipe child for at most 30 seconds, with the output of the command [input] as its standard input when
     * given: its exit code, or minus the signal that ended it, and its stderr, or its stdout too with [input].
     */
    private fun runPipeChild(mode: String, input: String? = null): PipeChildExit {
        val program = getenv("KERN_TERMINAL_PIPE_CHILD")?.toKString() ?: fail("KERN_TERMINAL_PIPE_CHILD is not set")
        // exec keeps the child's own death by signal visible to pclose; the shell would report it as an exit code.
        val command = "${program.shellQuoted()} ${mode.shellQuoted()}"
        val script = if (input == null) "exec 2>&1; exec $command" else "exec 2>&1; $input | $command"
        val exit = runShell(script, limit = 30.seconds)
        return PipeChildExit(exit.code, exit.output)
    }
}
