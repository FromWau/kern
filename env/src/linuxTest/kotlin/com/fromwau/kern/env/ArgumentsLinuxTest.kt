@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.env

import com.fromwau.kern.result.Ok
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString
import platform.posix.fgets
import platform.posix.getenv
import platform.posix.pclose
import platform.posix.popen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ArgumentsLinuxTest {
    @Test
    fun `the arguments are the words Gradle started the test program with and not its path`() {
        val words = (arguments() as Ok).value
        assertTrue(words.isNotEmpty() && words.all { it.startsWith("--ktest_") }, "$words")
    }

    @Test
    fun `a child reads an argument and a variable whose bytes are not UTF-8 as those bytes and not as text`() {
        val child = checkNotNull(getenv("KERN_ENV_ARGUMENTS_CHILD")?.toKString()) { "KERN_ENV_ARGUMENTS_CHILD unset" }
        // printf makes the bytes FF and FE, which no Kotlin String can hand a C call; env -i leaves only KERN_ENV_RAW.
        val script = "exec env -i \"KERN_ENV_RAW=\$(printf '\\376x')\" '$child' plain \"\$(printf 'a\\377b')\""

        assertEquals(listOf("706c61696e 61ff62", "fe78", "NotText(index=1, word=a\\xFFb)"), linesOf(script))
    }

    /** The lines `/bin/sh` prints running [script], which exits 0. */
    private fun linesOf(script: String): List<String> {
        val shell = checkNotNull(popen(script, "r")) { "popen failed" }
        val lines = mutableListOf<String>()
        memScoped {
            val buffer = allocArray<ByteVar>(LINE)
            while (true) lines += fgets(buffer, LINE, shell)?.toKString()?.trimEnd('\n') ?: break
        }
        assertEquals(0, pclose(shell))
        return lines
    }
}

private const val LINE = 4096
