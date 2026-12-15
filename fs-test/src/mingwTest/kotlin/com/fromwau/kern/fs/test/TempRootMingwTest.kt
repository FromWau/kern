package com.fromwau.kern.fs.test

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TempRootMingwTest {
    @Test
    fun `the temp root is absolute and the one GetTempPathW names`() {
        assertTrue(platformTempRoot().isAbsolute)
        assertEquals(systemTempRoot(), platformTempRoot())
    }
}
