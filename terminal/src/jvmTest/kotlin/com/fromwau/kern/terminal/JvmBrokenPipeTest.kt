package com.fromwau.kern.terminal

import com.fromwau.kern.result.errorOrNull
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

/** The program [JvmBrokenPipeTest] starts: writes lines through [defaultTerminal] until one fails, then says how. */
object JvmPipeChild {
    @JvmStatic
    fun main(args: Array<String>) {
        val terminal = defaultTerminal()
        repeat(1_000_000) {
            terminal.out("line\n")
            when (val failure = terminal.writeResult().errorOrNull()) {
                null -> Unit
                is WriteError.Unknown -> {
                    System.err.println("Unknown ${failure.stream} ${failure.detail} ${failure.cause?.javaClass?.name}")
                    return
                }
                else -> {
                    System.err.println("$failure")
                    return
                }
            }
        }
        System.err.println("no failure")
    }
}

class JvmBrokenPipeTest {
    @Test
    fun `a write to a closed pipe is Unknown with the JDK's message and the process lives on`() {
        val java = File(File(System.getProperty("java.home"), "bin"), "java").absolutePath
        val command = listOf(java, "-cp", System.getProperty("java.class.path"), JvmPipeChild::class.java.name)
        val stderrFile = File.createTempFile("kern-terminal-child", ".err").apply { deleteOnExit() }
        val builder = ProcessBuilder(command).redirectError(stderrFile)
        // The JDK's message is strerror's, in the child's locale.
        builder.environment()["LC_ALL"] = "C"
        val process = builder.start()
        // A deadline for the read below: killing the child ends its output.
        val watchdog = Thread { if (!process.waitFor(60, TimeUnit.SECONDS)) process.destroyForcibly() }
        watchdog.isDaemon = true
        watchdog.start()
        try {
            val first = process.inputStream.bufferedReader().readLine()
            process.inputStream.close()
            if (!process.waitFor(30, TimeUnit.SECONDS)) fail("the child did not exit")

            assertEquals("line", first)
            assertEquals(0, process.exitValue(), stderrFile.readText())
            // The last line: a JVM option picked up from the environment may print a line first.
            assertEquals("Unknown Out Broken pipe java.io.IOException", stderrFile.readLines().lastOrNull())
        } finally {
            process.destroyForcibly()
            stderrFile.delete()
        }
    }
}
