package com.fromwau.kern.terminal

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.toEscapedString
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.map
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.shellQuoted
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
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

/** The program [JvmBrokenPipeTest] starts to copy NUL-separated input: writes each record back with its separator. */
object JvmCopyRecordsChild {
    @JvmStatic
    fun main(args: Array<String>) {
        val terminal = defaultTerminal()
        for (record in terminal.readInRecordsWithSeparator(separator = 0)) {
            terminal.out(record.getOrElse { return System.err.println("$it") })
        }
    }
}

/** The program [JvmBrokenPipeTest] starts to write raw bytes: [RAW_BYTES] through `out(bytes)`, then [NAME_BYTES]. */
object JvmRawBytesChild {
    @JvmStatic
    fun main(args: Array<String>) {
        val terminal = defaultTerminal()
        terminal.out(RAW_BYTES)
        terminal.out(OsString.fromEncodedBytesOrNull(NAME_BYTES) ?: error("not a name here"))
    }
}

/** `caf`, then 0xE9, which is no UTF-8 on its own, then a NUL: the bytes `find -print0` writes for such a name. */
private val RAW_BYTES = byteArrayOf('c'.code.toByte(), 'a'.code.toByte(), 'f'.code.toByte(), 0xE9.toByte(), 0)

/** A name that is no UTF-8 with its NUL: [RAW_BYTES], or on Windows, whose names are WTF-8, `caf`, a lone surrogate. */
private val NAME_BYTES = if (hostOs == HostOs.Windows) {
    byteArrayOf('c'.code.toByte(), 'a'.code.toByte(), 'f'.code.toByte(), 0xED.toByte(), 0xA0.toByte(), 0x80.toByte(), 0)
} else {
    RAW_BYTES
}

class JvmBrokenPipeTest {
    @Test
    fun `bytes written through out reach standard output exactly as given`() {
        val process = ProcessBuilder(javaCommand(JvmRawBytesChild::class)).start()
        // A deadline for the read below: killing the child ends its output.
        val watchdog = Thread { if (!process.waitFor(60, TimeUnit.SECONDS)) process.destroyForcibly() }
        watchdog.isDaemon = true
        watchdog.start()
        try {
            val output = process.inputStream.readAllBytes()
            if (!process.waitFor(30, TimeUnit.SECONDS)) fail("the child did not exit")

            assertEquals(0, process.exitValue(), process.errorStream.bufferedReader().readText())
            assertContentEquals(RAW_BYTES + NAME_BYTES, output)
        } finally {
            process.destroyForcibly()
        }
    }

    @Test
    fun `find -print0 output read as NUL records comes name by name with its exact bytes`() {
        val child = javaCommand(JvmNulRecordsChild::class).joinToString(" ") { it.shellQuoted() }
        val input = "printf 'a b\\000caf\\351\\000new\\nline\\000\\000last'"
        val process = startPiped(input, child)
        try {
            val output = process.inputStream.bufferedReader().readText()
            if (!process.waitFor(90, TimeUnit.SECONDS)) fail("the child did not exit")

            assertEquals(0, process.exitValue(), process.errorStream.bufferedReader().readText())
            assertEquals(
                "[Success(value=a b), Success(value=caf\\xE9), Success(value=new\\nline), Success(value=), " +
                    "Success(value=last)]\n",
                output,
            )
        } finally {
            process.destroyForcibly()
        }
    }

    @Test
    fun `records written back with their separator copy the input byte for byte as head -z does`() {
        val child = javaCommand(JvmCopyRecordsChild::class).joinToString(" ") { it.shellQuoted() }
        // The bytes GNU `head -z` gives, written out as macOS's head has no -z.
        val headZOutputs = mapOf(
            "printf 'a\\000b'" to "a\u0000b",
            "printf 'a\\000b\\000'" to "a\u0000b\u0000",
        )
        for ((val input = key, val bytes = value) in headZOutputs) {
            val process = startPiped(input, child)
            try {
                val output = process.inputStream.readAllBytes()
                if (!process.waitFor(90, TimeUnit.SECONDS)) fail("the child did not exit")

                assertEquals(0, process.exitValue(), process.errorStream.bufferedReader().readText())
                assertContentEquals(bytes.encodeToByteArray(), output, input)
            } finally {
                process.destroyForcibly()
            }
        }
    }

    @Test
    fun `the first line of an input that never ends comes and the program ends as head -n 1 does`() {
        val child = javaCommand(JvmFirstLineChild::class).joinToString(" ") { it.shellQuoted() }
        val process = startPiped("yes", child)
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
            val message = if (hostOs == HostOs.Windows) "The pipe is being closed" else "Broken pipe"
            assertEquals("Unknown Out $message java.io.IOException", stderrFile.readLines().lastOrNull())
        } finally {
            process.destroyForcibly()
            stderrFile.delete()
        }
    }

    /**
     * Starts `input | child` in a shell. After 60 s it is killed with every process it started, so a read of its output
     * ends: killing the shell alone leaves the child holding the pipe. No `timeout`, which macOS lacks.
     */
    private fun startPiped(
        input: String,
        child: String,
    ): Process {
        val process = ProcessBuilder("sh", "-c", "$input | $child").start()
        val watchdog = Thread {
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                process.descendants().forEach { it.destroyForcibly() }
                process.destroyForcibly()
            }
        }
        watchdog.isDaemon = true
        watchdog.start()
        return process
    }
}
