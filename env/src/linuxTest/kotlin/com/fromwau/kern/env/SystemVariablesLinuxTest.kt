@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.env

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.fromSystemBytes
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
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
    fun `a value that is not UTF-8 keeps its bytes and is not text`() {
        val value = byteArrayOf('a'.code.toByte(), 0xFF.toByte(), 'b'.code.toByte())
        check(putenv(cString("KERN_ENV_RAW=".encodeToByteArray() + value)) == 0)
        try {
            val raw = OsString.fromSystemBytes(value)
            assertEquals(raw, SystemVariables.getOs("KERN_ENV_RAW"))
            assertEquals(raw, SystemVariables.allOs()[OsString("KERN_ENV_RAW")])
            assertEquals(Err(VariableError.NotText(raw)), SystemVariables["KERN_ENV_RAW"])
        } finally {
            check(unsetenv("KERN_ENV_RAW") == 0)
        }
    }

    @Test
    fun `a name that is not UTF-8 is listed as its bytes`() {
        val name = byteArrayOf('K'.code.toByte(), 0xE9.toByte())
        check(putenv(cString(name + "=1".encodeToByteArray())) == 0)
        try {
            assertEquals(OsString("1"), SystemVariables.allOs()[OsString.fromSystemBytes(name)])
        } finally {
            // glibc's putenv of a name without "=" removes it, and the name can only be given as these bytes.
            check(putenv(cString(name)) == 0)
        }
    }

    @Test
    fun `a UTF-8 value reads as its text`() {
        check(setenv("KERN_ENV_UTF8", "k\u00fc \u65e5\u672c", 1) == 0)
        try {
            assertEquals(Ok("k\u00fc \u65e5\u672c"), SystemVariables["KERN_ENV_UTF8"])
            assertEquals(OsString("k\u00fc \u65e5\u672c"), SystemVariables.allOs()[OsString("KERN_ENV_UTF8")])
        } finally {
            check(unsetenv("KERN_ENV_UTF8") == 0)
        }
    }

    @Test
    fun `a variable set after the start is read`() {
        check(setenv("KERN_ENV_LATER", "later", 1) == 0)
        try {
            assertEquals(Ok("later"), SystemVariables["KERN_ENV_LATER"])
            assertEquals(OsString("later"), SystemVariables.allOs()[OsString("KERN_ENV_LATER")])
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
