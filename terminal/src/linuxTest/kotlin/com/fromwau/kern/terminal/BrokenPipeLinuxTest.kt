@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.terminal

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.toKString
import platform.posix.SIGPIPE
import platform.posix.fread
import platform.posix.getenv
import platform.posix.pclose
import platform.posix.popen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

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

    private data class PipeChildExit(val code: Int, val stderr: String)

    /**
     * Runs the pipe child for at most 30 seconds, with the output of the command [input] as its standard input when
     * given: its exit code, or minus the signal that ended it, and its stderr, or its stdout too with [input].
     */
    private fun runPipeChild(mode: String, input: String? = null): PipeChildExit {
        val program = getenv("KERN_TERMINAL_PIPE_CHILD")?.toKString() ?: fail("KERN_TERMINAL_PIPE_CHILD is not set")
        // exec keeps the child's own death by signal visible to pclose; the shell would report it as an exit code.
        val command = "${program.shellQuoted()} ${mode.shellQuoted()}"
        val child = "timeout --preserve-status -s KILL 30 $command"
        val script = if (input == null) "exec 2>&1; exec $child" else "exec 2>&1; $input | $child"
        val shell = popen(script, "r") ?: fail("popen failed")
        val stderr = StringBuilder()
        memScoped {
            val buffer = allocArray<ByteVar>(4096)
            while (true) {
                val count = fread(buffer, 1u, 4096u, shell).toInt()
                if (count <= 0) break
                stderr.append(buffer.readBytes(count).decodeToString())
            }
        }
        val status = pclose(shell)
        val signalled = status and 0x7f
        val code = if (signalled == 0) (status shr 8) and 0xff else -signalled
        return PipeChildExit(code, stderr.toString())
    }
}
