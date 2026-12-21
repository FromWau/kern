@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.dirs

import com.fromwau.kern.env.SystemVariables
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toWideString
import com.fromwau.kern.result.assertSuccess
import kotlinx.cinterop.ExperimentalForeignApi
import platform.windows.SetEnvironmentVariableW
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class BaseDirsMingwTest {
    @Test
    fun `a folder whose name is not ASCII reads as it is set`() {
        val config = "C:\\Users\\J\u00FCrgen \u65E5\u672C\\AppData\\Roaming"
        withVariables("APPDATA" to config) {
            assertEquals(Path(config), BaseDirsFactory().create().assertSuccess().configHome)
        }
    }

    @Test
    fun `a folder whose name holds a lone surrogate keeps its units`() {
        val config = "C:\\Users\\caf" + Char(0xD800) + "\\AppData\\Roaming"
        withVariables("APPDATA" to config) {
            assertEquals(Path(config), BaseDirsFactory().create().assertSuccess().configHome)
        }
    }

    @Test
    fun `the account home is the profile folder Windows names`() {
        val home = assertNotNull(BaseDirs.accountHome())
        assertTrue(home.isAbsolute, "$home")
    }

    @Test
    fun `without USERPROFILE the home is the profile folder and never HOME`() {
        withVariables("USERPROFILE" to null, "HOME" to "C:\\elsewhere") {
            assertEquals(BaseDirs.accountHome(), BaseDirsFactory().create().assertSuccess().home)
        }
    }

    /**
     * Runs [test] with each of [values] set, or removed where its value is null, then puts back each as it was, a
     * variable that was not set removed again.
     */
    private fun withVariables(
        vararg values: Pair<String, String?>,
        test: () -> Unit,
    ) {
        val before = values.associate { (val name = first) -> name to SystemVariables.getOs(name)?.toWideString() }
        try {
            values.forEach { (val name = first, val value = second) -> set(name, value) }
            test()
        } finally {
            before.forEach { (val name = key, val value) -> set(name, value) }
        }
    }

    /** Sets [name] to [value], or removes it where [value] is null, which may already be the case. */
    private fun set(
        name: String,
        value: String?,
    ) {
        val done = SetEnvironmentVariableW(name, value) != 0
        check(done || value == null) { "setting $name failed" }
    }
}
