package com.fromwau.kern.env

import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.test.support.javaExecutable
import com.fromwau.kern.test.support.runToEnd
import com.fromwau.kern.test.support.testClassPath
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue

class LocaleTest {
    @Test
    fun `a JVM on Linux without a UTF-8 locale reads a UTF-8 value as UTF-8`() {
        val output = valueAsChildJvmReadsIt(byteArrayOf(0x6B, 0xC3.toByte(), 0xBC.toByte()), PrintKernP::class.java)

        assertEquals("6b fc", output)
    }

    @Test
    fun `a JVM on Linux reads a value that is not UTF-8 as the bytes it started with`() {
        val output = valueAsChildJvmReadsIt(byteArrayOf(0x61, 0xFF.toByte(), 0x62), PrintKernPBytes::class.java)

        assertEquals("61 ff 62", output)
    }

    /** The last line [main] prints in a child JVM started without a locale and with KERN_P set to [value]. */
    private fun valueAsChildJvmReadsIt(
        value: ByteArray,
        main: Class<*>,
    ): String? {
        // Only a JVM on Linux reads the bytes the process started with; elsewhere the locale decides.
        assumeTrue(System.getProperty("os.name") == "Linux", "not Linux")
        // bash hands the value's bytes on as they are; dash, a common /bin/sh, may insert its own escape byte.
        val bash = listOf("/bin/bash", "/usr/bin/bash").firstOrNull { Files.isExecutable(Paths.get(it)) }
        assumeTrue(bash != null, "no bash")
        // The bytes from a file, so this JVM's own locale, which may not be UTF-8, never encodes them.
        val file = Files.createTempFile("kern-env-value", ".txt")
        try {
            Files.write(file, value)
            val script = "KERN_P=\"\$(cat \"\$4\")\" exec \"\$1\" -cp \"\$2\" \"\$3\""
            val command = listOf(checkNotNull(bash), "-c", script, "bash", javaExecutable, testClassPath)
            // No LANG or LC_* at all: the child JVM's own decoding is then ASCII.
            val run = runToEnd(command + main.name + file.toString(), inherit = false)

            assertEquals(0, run.code, run.output)
            return run.output.lines().lastOrNull { it.isNotBlank() }
        } finally {
            Files.deleteIfExists(file)
        }
    }
}

/** Prints the code points of KERN_P as SystemVariables reads them, in hex, so the output's encoding cannot matter. */
object PrintKernP {
    @JvmStatic
    fun main(args: Array<String>) {
        println(SystemVariables["KERN_P"].getOrNull().orEmpty().map { it.code.toString(16) }.joinToString(" "))
    }
}

/** Prints the bytes SystemVariables holds for KERN_P, in hex. */
object PrintKernPBytes {
    @JvmStatic
    fun main(args: Array<String>) {
        val bytes = SystemVariables.getOs("KERN_P")?.encodedBytes() ?: byteArrayOf()
        println(bytes.joinToString(" ") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') })
    }
}
