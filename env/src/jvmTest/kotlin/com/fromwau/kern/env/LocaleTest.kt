package com.fromwau.kern.env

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
        // Only a JVM on Linux reads the bytes the process started with; elsewhere the locale decides.
        assumeTrue(System.getProperty("os.name") == "Linux", "not Linux")
        // bash hands the value's bytes on as they are; dash, a common /bin/sh, may insert its own escape byte.
        val bash = listOf("/bin/bash", "/usr/bin/bash").firstOrNull { Files.isExecutable(Paths.get(it)) }
        assumeTrue(bash != null, "no bash")
        // The UTF-8 bytes of "kü" from a file, so this JVM's own locale, which may not be UTF-8, never encodes them.
        val value = Files.createTempFile("kern-env-value", ".txt")
        try {
            Files.write(value, byteArrayOf(0x6B, 0xC3.toByte(), 0xBC.toByte()))
            val script = "KERN_P=\"\$(cat \"\$4\")\" exec \"\$1\" -cp \"\$2\" \"\$3\""
            val command = listOf(checkNotNull(bash), "-c", script, "bash", javaExecutable, testClassPath)
            val main = PrintKernP::class.java.name
            // No LANG or LC_* at all: the child JVM's own decoding is then ASCII.
            val run = runToEnd(command + main + value.toString(), inherit = false)

            assertEquals(0, run.code, run.output)
            assertEquals("6b fc", run.output.lines().lastOrNull { it.isNotBlank() }, run.output)
        } finally {
            Files.deleteIfExists(value)
        }
    }
}

/** Prints the code points of KERN_P as SystemVariables reads them, in hex, so the output's encoding cannot matter. */
object PrintKernP {
    @JvmStatic
    fun main(args: Array<String>) {
        println(SystemVariables["KERN_P"].orEmpty().map { it.code.toString(16) }.joinToString(" "))
    }
}
