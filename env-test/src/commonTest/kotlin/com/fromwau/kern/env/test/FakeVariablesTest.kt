package com.fromwau.kern.env.test

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FakeVariablesTest {
    @Test
    fun `a fake holds exactly its variables`() {
        val variables = FakeVariables(mapOf("LANG" to "de_AT.UTF-8", "EMPTY" to ""))

        assertEquals("de_AT.UTF-8", variables["LANG"])
        assertEquals("", variables["EMPTY"])
        assertNull(variables["PATH"])
        assertEquals(mapOf("LANG" to "de_AT.UTF-8", "EMPTY" to ""), variables.all())
    }

    @Test
    fun `an empty fake has nothing set`() {
        assertEquals(emptyMap(), FakeVariables().all())
    }
}
