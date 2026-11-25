package com.fromwau.kern.env

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SharedMapTest {
    @Test
    fun `the map all returns cannot change what get reads`() {
        val before = SystemVariables["KERN_ENV_PROBE"]
        val changed = runCatching {
            (SystemVariables.all() as MutableMap<String, String>)["KERN_ENV_PROBE"] = "changed"
        }

        assertTrue(changed.isFailure, "the map could be changed")
        assertEquals(before, SystemVariables["KERN_ENV_PROBE"])
    }
}
