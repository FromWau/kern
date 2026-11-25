package com.fromwau.kern.env

import platform.windows.SetEnvironmentVariableW
import kotlin.test.Test
import kotlin.test.assertEquals

class SystemVariablesMingwTest {
    @Test
    fun `a name with an unpaired surrogate is not listed since no name could read it`() {
        check(SetEnvironmentVariableW("KERN_ENV_\uD800", "x") != 0)
        try {
            assertEquals(emptyList(), SystemVariables.all().keys.filter { it.startsWith("KERN_ENV_\uD800") })
        } finally {
            SetEnvironmentVariableW("KERN_ENV_\uD800", null)
        }
    }

    @Test
    fun `an empty value reads as empty after a lookup of a variable that is not set`() {
        check(SetEnvironmentVariableW("KERN_ENV_EMPTY", "") != 0)
        try {
            assertEquals(null, SystemVariables["KERN_ENV_NOT_SET"])
            assertEquals("", SystemVariables["KERN_ENV_EMPTY"])
        } finally {
            SetEnvironmentVariableW("KERN_ENV_EMPTY", null)
        }
    }

    @Test
    fun `a name matches only in the case Windows stores it`() {
        check(SetEnvironmentVariableW("KERN_Env_Case", "x") != 0)
        try {
            val all = SystemVariables.all()
            assertEquals("x", SystemVariables["KERN_Env_Case"])
            assertEquals(listOf(null, null), listOf(SystemVariables["KERN_ENV_CASE"], SystemVariables["kern_env_case"]))
            assertEquals(listOf("x", null), listOf(all["KERN_Env_Case"], all["KERN_ENV_CASE"]))
        } finally {
            SetEnvironmentVariableW("KERN_Env_Case", null)
        }
    }

    @Test
    fun `a value outside the ANSI code page set since the start reads the same by name and in all`() {
        val value = "Привет ü 日本"
        check(SetEnvironmentVariableW("KERN_ENV_WIDE", value) != 0)
        try {
            assertEquals(value, SystemVariables["KERN_ENV_WIDE"])
            assertEquals(value, SystemVariables.all()["KERN_ENV_WIDE"])
        } finally {
            SetEnvironmentVariableW("KERN_ENV_WIDE", null)
        }
    }

    @Test
    fun `a value with an unpaired surrogate reads with U+FFFD in its place`() {
        check(SetEnvironmentVariableW("KERN_ENV_LONE", "a\uD800b") != 0)
        try {
            assertEquals("a\uFFFDb", SystemVariables["KERN_ENV_LONE"])
            assertEquals("a\uFFFDb", SystemVariables.all()["KERN_ENV_LONE"])
        } finally {
            SetEnvironmentVariableW("KERN_ENV_LONE", null)
        }
    }
}
