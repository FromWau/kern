package com.fromwau.kern.env

import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import platform.windows.SetEnvironmentVariableW
import kotlin.test.Test
import kotlin.test.assertEquals

class SystemVariablesMingwTest {
    @Test
    fun `a name with an unpaired surrogate is listed with its units and read by that name`() {
        check(SetEnvironmentVariableW("KERN_ENV_\uD800", "x") != 0)
        try {
            assertEquals(OsString("x"), SystemVariables.allOs()[OsString("KERN_ENV_\uD800")])
            assertEquals(OsString("x"), SystemVariables.getOs("KERN_ENV_\uD800"))
        } finally {
            SetEnvironmentVariableW("KERN_ENV_\uD800", null)
        }
    }

    @Test
    fun `an empty value reads as empty after a lookup of a variable that is not set`() {
        check(SetEnvironmentVariableW("KERN_ENV_EMPTY", "") != 0)
        try {
            assertEquals(Err(VariableError.NotPresent), SystemVariables["KERN_ENV_NOT_SET"])
            assertEquals(Ok(""), SystemVariables["KERN_ENV_EMPTY"])
        } finally {
            SetEnvironmentVariableW("KERN_ENV_EMPTY", null)
        }
    }

    @Test
    fun `a name matches in any case and all keeps the case Windows stores it in`() {
        check(SetEnvironmentVariableW("KERN_Env_Case", "x") != 0)
        try {
            val all = SystemVariables.allOs()
            val asked = listOf("KERN_Env_Case", "KERN_ENV_CASE", "kern_env_case")
            assertEquals(listOf(Ok("x"), Ok("x"), Ok("x")), asked.map { SystemVariables[it] })
            assertEquals(
                listOf(OsString("x"), null),
                listOf(all[OsString("KERN_Env_Case")], all[OsString("KERN_ENV_CASE")]),
            )
        } finally {
            SetEnvironmentVariableW("KERN_Env_Case", null)
        }
    }

    @Test
    fun `PATH reads the path whatever case Windows stores its name in`() {
        val stored = SystemVariables.allOs().entries.single { it.key.toString().equals("PATH", ignoreCase = true) }
        assertEquals(
            listOf(stored.value, stored.value),
            listOf(SystemVariables.getOs("PATH"), SystemVariables.getOs("path")),
        )
    }

    @Test
    fun `a name differing in the case of a non-ASCII letter matches as Windows matches it`() {
        check(SetEnvironmentVariableW("KERN_ENV_É", "y") != 0)
        try {
            assertEquals(Ok("y"), SystemVariables["kern_env_é"])
        } finally {
            SetEnvironmentVariableW("KERN_ENV_É", null)
        }
    }

    @Test
    fun `a value outside the ANSI code page set since the start reads the same by name and in all`() {
        val value = "Привет ü 日本"
        check(SetEnvironmentVariableW("KERN_ENV_WIDE", value) != 0)
        try {
            assertEquals(Ok(value), SystemVariables["KERN_ENV_WIDE"])
            assertEquals(OsString(value), SystemVariables.allOs()[OsString("KERN_ENV_WIDE")])
        } finally {
            SetEnvironmentVariableW("KERN_ENV_WIDE", null)
        }
    }

    @Test
    fun `a value with an unpaired surrogate keeps its unit and is not text`() {
        check(SetEnvironmentVariableW("KERN_ENV_LONE", "a\uD800b") != 0)
        try {
            val lone = OsString("a\uD800b")
            assertEquals(lone, SystemVariables.getOs("KERN_ENV_LONE"))
            assertEquals(lone, SystemVariables.allOs()[OsString("KERN_ENV_LONE")])
            assertEquals(Err(VariableError.NotText(lone)), SystemVariables["KERN_ENV_LONE"])
        } finally {
            SetEnvironmentVariableW("KERN_ENV_LONE", null)
        }
    }
}
