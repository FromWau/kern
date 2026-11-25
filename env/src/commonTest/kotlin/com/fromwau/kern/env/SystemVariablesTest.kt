package com.fromwau.kern.env

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SystemVariablesTest {
    // Set by the build for every test task.
    private val probe = "kern env probe"

    @Test
    fun `a variable this process started with is read by name and in all`() {
        assertEquals(probe, SystemVariables["KERN_ENV_PROBE"])
        assertEquals(probe, SystemVariables.all()["KERN_ENV_PROBE"])
    }

    @Test
    fun `a variable that is not set is null and missing from all`() {
        assertNull(SystemVariables["KERN_ENV_NOT_SET"])
        assertNull(SystemVariables.all()["KERN_ENV_NOT_SET"])
    }

    @Test
    fun `a name that is empty or holds an equals sign or NUL is never set`() {
        // KERN_ENV_EQ is B=c: a lookup matching a prefix up to "=" would answer c for "KERN_ENV_EQ=B".
        assertNull(SystemVariables["KERN_ENV_EQ=B"])
        assertNull(SystemVariables["KERN_ENV_PROBE\u0000x"])
        assertNull(SystemVariables[""])
    }

    @Test
    fun `a name an object has from its prototype is not set`() {
        assertNull(SystemVariables["toString"])
        assertNull(SystemVariables["constructor"])
        assertNull(SystemVariables["__proto__"])
    }

    @Test
    fun `every variable in all reads the same by name`() {
        val all = SystemVariables.all()
        assertEquals(all, all.mapValues { (name, _) -> SystemVariables[name] })
    }
}
