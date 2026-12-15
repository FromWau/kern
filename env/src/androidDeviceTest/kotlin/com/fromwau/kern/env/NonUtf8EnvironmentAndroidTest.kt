package com.fromwau.kern.env

import android.system.Os
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.fromSystemBytes
import com.fromwau.kern.result.Err
import org.junit.After
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An environment entry that is not UTF-8, which only native code can set. libcore's Os would hand it to JNI's
 * NewStringUTF, which under CheckJNI, on here, aborts the process.
 */
class NonUtf8EnvironmentAndroidTest {
    private val latin1 = byteArrayOf('c'.code.toByte(), 'a'.code.toByte(), 'f'.code.toByte(), 0xE9.toByte())
    private val latin1Value = "KERN_ENV_LATIN1".encodeToByteArray()
    private val setLater = "KERN_ENV_SET_LATER".encodeToByteArray()

    @After
    fun unset() {
        listOf(latin1, latin1Value, setLater).forEach { assertEquals(0, RawEnvironment.unsetenv(it)) }
    }

    @Test
    fun `a value not in UTF-8 is read by name as the system holds it`() {
        set(latin1Value, latin1)

        assertEquals(OsString.fromSystemBytes(latin1), SystemVariables.getOs("KERN_ENV_LATIN1"))
    }

    @Test
    fun `a value not in UTF-8 read by name as text is not text`() {
        set(latin1Value, latin1)

        assertEquals(Err(VariableError.NotText(OsString.fromSystemBytes(latin1))), SystemVariables["KERN_ENV_LATIN1"])
    }

    @Test
    fun `a value not in UTF-8 is in all as the system holds it`() {
        set(latin1Value, latin1)

        assertEquals(OsString.fromSystemBytes(latin1), SystemVariables.allOs()[OsString("KERN_ENV_LATIN1")])
    }

    @Test
    fun `a name not in UTF-8 is in all as the system holds it`() {
        set(latin1, "x".encodeToByteArray())

        assertEquals(OsString("x"), SystemVariables.allOs()[OsString.fromSystemBytes(latin1)])
    }

    @Test
    fun `a name not in UTF-8 leaves another variable readable by name`() {
        set(latin1, "x".encodeToByteArray())

        assertEquals(OsString("kern env probe"), SystemVariables.getOs("KERN_ENV_PROBE"))
    }

    @Test
    fun `a variable native code sets after start is read by name and in all`() {
        assertNull(SystemVariables.getOs("KERN_ENV_SET_LATER"))
        set(setLater, "native".encodeToByteArray())

        assertEquals(OsString("native"), SystemVariables.getOs("KERN_ENV_SET_LATER"))
        assertEquals(OsString("native"), SystemVariables.allOs()[OsString("KERN_ENV_SET_LATER")])
    }

    @Test
    fun `a variable Os sets after start is read by name and in all`() {
        assertNull(SystemVariables.getOs("KERN_ENV_SET_LATER"))
        Os.setenv("KERN_ENV_SET_LATER", "through Os", true)

        assertEquals(OsString("through Os"), SystemVariables.getOs("KERN_ENV_SET_LATER"))
        assertEquals(OsString("through Os"), SystemVariables.allOs()[OsString("KERN_ENV_SET_LATER")])
    }

    @Test
    fun `the read through Os without the JNI library finds a name without listing the others`() {
        set(latin1, "x".encodeToByteArray())

        assertTrue(osWorks)
        assertEquals(OsString("kern env probe"), AndroidEnvironment.Decoded.variable("KERN_ENV_PROBE"))
    }

    private fun set(
        name: ByteArray,
        value: ByteArray,
    ) {
        assertEquals(0, RawEnvironment.setenv(name, value))
    }
}
