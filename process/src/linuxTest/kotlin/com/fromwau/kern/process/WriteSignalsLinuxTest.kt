@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.process

import com.fromwau.kern.terminal.shellQuoted
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.toKString
import platform.posix.EFBIG
import platform.posix.EPIPE
import platform.posix.SIGPIPE
import platform.posix.SIGXFSZ
import platform.posix.fread
import platform.posix.getenv
import platform.posix.pclose
import platform.posix.popen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

class WriteSignalsLinuxTest {
    @Test
    fun `without the call a write to a closed pipe ends the process by SIGPIPE`() {
        val run = run("closed pipe")
        assertEquals(-SIGPIPE, run.code, run.toString())
    }

    @Test
    fun `after the call a write to a closed pipe fails with EPIPE and the process goes on`() {
        val run = run("handle then closed pipe")
        val expected = listOf("handle ok", "handled pipe=handler xfsz=handler", "write -1 errno $EPIPE")
        assertEquals(expected, run.after, run.toString())
        assertEquals(0, run.code, run.toString())
    }

    @Test
    fun `without the call a write past the file size limit ends the process by SIGXFSZ`() {
        val run = run("file too big")
        assertEquals(-SIGXFSZ, run.code, run.toString())
    }

    @Test
    fun `after the call a write past the file size limit fails with EFBIG`() {
        val run = run("handle then file too big")
        assertEquals("write 1 then -1 errno $EFBIG", run.after.last(), run.toString())
        assertEquals(0, run.code, run.toString())
    }

    @Test
    fun `an ignore the program started with gives way to the handler`() {
        val run = run("ignore then handle")
        assertEquals("after pipe=handler xfsz=handler", run.after.last(), run.toString())
    }

    @Test
    fun `a program started after the call dies by SIGPIPE even when this one started with it ignored`() {
        val run = run("ignore then handle then exec")
        assertEquals(-SIGPIPE, run.code, run.toString())
    }

    @Test
    fun `a program started after the call still dies by SIGPIPE`() {
        val run = run("handle then exec")
        assertEquals(-SIGPIPE, run.code, run.toString())
        assertEquals(emptyList(), run.after.filter { it == "survived" }, run.toString())
    }

    @Test
    fun `ending by a broken pipe after the call dies by SIGPIPE`() {
        val run = run("handle then end")
        assertEquals(-SIGPIPE, run.code, run.toString())
        assertEquals(emptyList(), run.after.filter { it.startsWith("end") }, run.toString())
    }

    @Test
    fun `ending by a broken pipe dies by SIGPIPE even when the program ignored it`() {
        val run = run("ignore then end")
        assertEquals(-SIGPIPE, run.code, run.toString())
    }

    @Test
    fun `ending by a broken pipe after a shutdown request exits with the request's code`() {
        val run = run("stop interrupted then end")
        assertEquals(130, run.code, run.toString())
    }

    @Test
    fun `ending by a broken pipe while a shutdown handler runs waits for it and exits with its code`() {
        val run = run("handler interrupted then end")
        assertEquals(listOf("install ok", "handler done"), run.after, run.toString())
        assertEquals(130, run.code, run.toString())
    }

    @Test
    fun `ending by a broken pipe inside a shutdown handler dies by SIGPIPE`() {
        val run = run("handler ends by broken pipe")
        assertEquals(-SIGPIPE, run.code, run.toString())
    }

    @Test
    fun `a second call answers ok and changes nothing`() {
        val run = run("handle twice")
        val once = listOf("handle ok", "handled pipe=handler xfsz=handler")
        assertEquals(once + once, run.after, run.toString())
    }

    @Test
    fun `a handler the program already set stays`() {
        val run = run("own handler then handle")
        assertEquals("pipe kept", run.after.last(), run.toString())
    }

    @Test
    fun `a three-argument handler the program already set stays`() {
        val run = run("own siginfo handler then handle")
        assertEquals("xfsz kept", run.after.last(), run.toString())
    }

    @Test
    fun `a default set with the three-argument flag is replaced like any default`() {
        val run = run("siginfo default then closed pipe")
        val expected = listOf("handle ok", "handled pipe=handler xfsz=handler", "write -1 errno $EPIPE")
        assertEquals(expected, run.after, run.toString())
        assertEquals(0, run.code, run.toString())
    }

    /** What the child printed after its first line, and its exit code, or minus the signal that ended it. */
    private data class Run(val after: List<String>, val code: Int)

    private fun run(mode: String): Run {
        val program = getenv("KERN_PROCESS_WRITE_CHILD")?.toKString() ?: fail("KERN_PROCESS_WRITE_CHILD is not set")
        val script = "exec timeout --preserve-status -s KILL 60 ${program.shellQuoted()} ${mode.shellQuoted()}"
        val shell = popen(script, "r") ?: fail("popen failed")
        val output = StringBuilder()
        memScoped {
            val buffer = allocArray<ByteVar>(4096)
            while (true) {
                val count = fread(buffer, 1u, 4096u, shell).toInt()
                if (count <= 0) break
                output.append(buffer.readBytes(count).decodeToString())
            }
        }
        val status = pclose(shell)
        val lines = output.lines().filter { it.isNotEmpty() }
        // timeout passes on its child's death by a signal by dying of the same signal.
        return Run(lines.drop(1), exitCodeOf(status))
    }
}
