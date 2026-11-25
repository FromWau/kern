@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.env

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.set
import platform.posix.putenv
import platform.posix.setenv
import platform.posix.unsetenv
import kotlin.test.Test
import kotlin.test.assertEquals

class SystemVariablesLinuxTest {
    @Test
    fun `a value that is not UTF-8 reads with U+FFFD in place of the bad byte`() {
        val value = byteArrayOf('a'.code.toByte(), 0xFF.toByte(), 'b'.code.toByte())
        val entry = "KERN_ENV_RAW=".encodeToByteArray() + value
        // putenv keeps the memory it is given, so it is never freed.
        val memory = nativeHeap.allocArray<ByteVar>(entry.size + 1)
        entry.forEachIndexed { index, byte -> memory[index] = byte }
        memory[entry.size] = 0
        check(putenv(memory) == 0)
        try {
            assertEquals("a\uFFFDb", SystemVariables["KERN_ENV_RAW"])
            assertEquals("a\uFFFDb", SystemVariables.all()["KERN_ENV_RAW"])
        } finally {
            check(unsetenv("KERN_ENV_RAW") == 0)
        }
    }

    @Test
    fun `a name that is not UTF-8 is not listed since no name could read it`() {
        val name = byteArrayOf('K'.code.toByte(), 0xE9.toByte())
        check(putenv(cString(name + "=1".encodeToByteArray())) == 0)
        try {
            assertEquals(emptyList(), SystemVariables.all().keys.filter { it.startsWith("K\uFFFD") })
        } finally {
            // glibc's putenv of a name without "=" removes it, and the name can only be given as these bytes.
            check(putenv(cString(name)) == 0)
        }
    }

    @Test
    fun `a UTF-8 value reads as its text`() {
        check(setenv("KERN_ENV_UTF8", "k\u00fc \u65e5\u672c", 1) == 0)
        try {
            assertEquals("k\u00fc \u65e5\u672c", SystemVariables["KERN_ENV_UTF8"])
            assertEquals("k\u00fc \u65e5\u672c", SystemVariables.all()["KERN_ENV_UTF8"])
        } finally {
            check(unsetenv("KERN_ENV_UTF8") == 0)
        }
    }

    @Test
    fun `a variable set after the start is read`() {
        check(setenv("KERN_ENV_LATER", "later", 1) == 0)
        try {
            assertEquals("later", SystemVariables["KERN_ENV_LATER"])
            assertEquals("later", SystemVariables.all()["KERN_ENV_LATER"])
        } finally {
            check(unsetenv("KERN_ENV_LATER") == 0)
        }
    }

    /** [bytes] as a C string that putenv may keep, so it is never freed. */
    private fun cString(bytes: ByteArray): CPointer<ByteVar> {
        val memory = nativeHeap.allocArray<ByteVar>(bytes.size + 1)
        bytes.forEachIndexed { index, byte -> memory[index] = byte }
        memory[bytes.size] = 0
        return memory
    }
}
