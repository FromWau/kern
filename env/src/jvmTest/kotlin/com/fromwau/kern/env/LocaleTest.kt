package com.fromwau.kern.env

import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LocaleTest {
    @Test
    fun `a JVM on Linux without a UTF-8 locale reads a UTF-8 value as UTF-8`() {
        // Only a JVM on Linux reads the bytes the process started with; elsewhere the locale decides.
        assumeTrue(System.getProperty("os.name") == "Linux", "not Linux")
        // bash hands the value's bytes on as they are; dash, a common /bin/sh, may insert its own escape byte.
        val bash = listOf("/bin/bash", "/usr/bin/bash").firstOrNull { Files.isExecutable(Paths.get(it)) }
        assumeTrue(bash != null, "no bash")
        val java = Paths.get(System.getProperty("java.home"), "bin", "java").toString()
        // The UTF-8 bytes of "kü" from a file, so this JVM's own locale, which may not be UTF-8, never encodes them.
        val value = Files.createTempFile("kern-env-value", ".txt")
        // To a file, so the wait below bounds a child that never ends instead of a read that never returns.
        val output = Files.createTempFile("kern-env-locale", ".txt")
        try {
            Files.write(value, byteArrayOf(0x6B, 0xC3.toByte(), 0xBC.toByte()))
            val script = "KERN_P=\"\$(cat \"\$4\")\" exec \"\$1\" -cp \"\$2\" \"\$3\""
            val classPath = System.getProperty("java.class.path")
            val builder = ProcessBuilder(
                bash, "-c", script, "bash", java, classPath, PrintKernP::class.java.name, value.toString(),
            )
            // No LANG or LC_* at all: the child JVM's own decoding is then ASCII.
            builder.environment().clear()
            val process = builder.redirectErrorStream(true).redirectOutput(output.toFile()).start()

            val ended = process.waitFor(60, TimeUnit.SECONDS)
            if (!ended) process.destroyForcibly()
            val printed = Files.readAllBytes(output).decodeToString()
            assertTrue(ended, "the child JVM did not end: $printed")
            assertEquals(0, process.exitValue(), printed)
            assertEquals("6b fc", printed.lines().lastOrNull { it.isNotBlank() }, printed)
        } finally {
            Files.deleteIfExists(value)
            Files.deleteIfExists(output)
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
