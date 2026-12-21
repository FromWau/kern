package com.fromwau.kern.env

import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SystemVariablesTest {
    // Set by the build for every test task.
    private val probe = "kern env probe"

    @Test
    fun `a variable this process started with is read by name as text and as the system holds it and in all`() {
        assertEquals(Ok(probe), SystemVariables["KERN_ENV_PROBE"])
        assertEquals(OsString(probe), SystemVariables.getOs("KERN_ENV_PROBE"))
        assertEquals(OsString(probe), SystemVariables.allOs()[OsString("KERN_ENV_PROBE")])
    }

    @Test
    fun `a variable that is not set is not present and missing from all`() {
        assertEquals(Err(VariableError.NotPresent), SystemVariables["KERN_ENV_NOT_SET"])
        assertNull(SystemVariables.getOs("KERN_ENV_NOT_SET"))
        assertNull(SystemVariables.allOs()[OsString("KERN_ENV_NOT_SET")])
    }

    @Test
    fun `a name that is empty or holds an equals sign or NUL is never set`() {
        // KERN_ENV_EQ is B=c: a lookup matching a prefix up to "=" would answer c for "KERN_ENV_EQ=B".
        assertNull(SystemVariables.getOs("KERN_ENV_EQ=B"))
        assertNull(SystemVariables.getOs("KERN_ENV_PROBE\u0000x"))
        assertNull(SystemVariables.getOs(""))
    }

    @Test
    fun `a name an object has from its prototype is not set`() {
        assertNull(SystemVariables.getOs("toString"))
        assertNull(SystemVariables.getOs("constructor"))
        assertNull(SystemVariables.getOs("__proto__"))
    }

    @Test
    fun `every variable in all reads the same by name`() {
        val textNamed = SystemVariables.allOs().filterKeys { it.toStringOrNull() != null }
        assertEquals(textNamed, textNamed.mapValues { (val name = key) -> SystemVariables.getOs(name.toString()) })
    }

    @Test
    fun `all answers what allOs holds as text or names its first entry that is not`() {
        val entries = SystemVariables.allOs().entries
        val firstNotText = entries.firstOrNull { (val name = key, val value) ->
            name.toStringOrNull() == null || value.toStringOrNull() == null
        }
        val expected = if (firstNotText == null) {
            Ok(entries.associate { (val name = key, val value) -> name.toString() to value.toString() })
        } else {
            Err(VariablesError.NotText(firstNotText.key, firstNotText.value))
        }

        assertEquals(expected, SystemVariables.all())
    }
}
