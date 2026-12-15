package com.fromwau.kern.env

import com.fromwau.kern.path.OsString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SharedMapTest {
    @Test
    fun `the map all returns cannot change what get reads`() {
        val before = SystemVariables.getOs("KERN_ENV_PROBE")
        val changed = runCatching {
            val shared = SystemVariables.allOs() as MutableMap<OsString, OsString>
            shared[OsString("KERN_ENV_PROBE")] = OsString("changed")
        }

        assertTrue(changed.isFailure, "the map could be changed")
        assertEquals(before, SystemVariables.getOs("KERN_ENV_PROBE"))
    }
}
