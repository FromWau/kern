package com.fromwau.kern.terminal

import com.fromwau.kern.path.toEscapedString
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.result.map
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.shellQuoted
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
                    val cause = failure.cause
                    System.err.println("Unknown ${failure.stream} ${cause?.message} ${cause?.javaClass?.name}")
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

/** The program [JvmBrokenPipeTest] starts with endless input: prints the first line of its standard input. */
object JvmFirstLineChild {
    @JvmStatic
    fun main(args: Array<String>) {
        val terminal = defaultTerminal()
        terminal.out("${terminal.readInLines().firstOrNull()}\n")
    }
}

/** The program [JvmBrokenPipeTest] starts with NUL-separated input: prints each record of it, escaped. */
object JvmNulRecordsChild {
    @JvmStatic
    fun main(args: Array<String>) {
        val terminal = defaultTerminal()
        val records = terminal.readInRecords(separator = 0).map { record -> record.map { it.toEscapedString() } }
        terminal.out("${records.toList()}\n")
    }
}

class JvmBrokenPipeTest {
    @Test
    fun `find -print0 output read as NUL records comes name by name with its exact bytes`() {
        val child = javaCommand(JvmNulRecordsChild::class).joinToString(" ") { it.shellQuoted() }
        val input = "printf 'a b\\000caf\\351\\000new\\nline\\000\\000last'"
        val process = ProcessBuilder("sh", "-c", "$input | timeout -s KILL 60 $child").start()
        try {
            val output = process.inputStream.bufferedReader().readText()
            if (!process.waitFor(90, TimeUnit.SECONDS)) fail("the child did not exit")

            assertEquals(0, process.exitValue(), process.errorStream.bufferedReader().readText())
            assertEquals(
                "[Success(value=a b), Success(value=caf\\xE9), Success(value=new\nline), Success(value=), " +
                    "Success(value=last)]\n",
                output,
            )
        } finally {
            process.destroyForcibly()
        }
    }

    @Test
    fun `the first line of an input that never ends comes and the program ends as head -n 1 does`() {
        val child = javaCommand(JvmFirstLineChild::class).joinToString(" ") { it.shellQuoted() }
        val process = ProcessBuilder("sh", "-c", "yes | timeout -s KILL 60 $child").start()
        try {
            val output = process.inputStream.bufferedReader().readText()
            if (!process.waitFor(90, TimeUnit.SECONDS)) fail("the child did not exit")

            assertEquals(0, process.exitValue(), process.errorStream.bufferedReader().readText())
            assertEquals("Success(value=y)\n", output)
        } finally {
            process.destroyForcibly()
        }
    }

    @Test
    fun `a write to a closed pipe is Unknown with the JDK's exception and the process lives on`() {
        val command = javaCommand(JvmPipeChild::class)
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
