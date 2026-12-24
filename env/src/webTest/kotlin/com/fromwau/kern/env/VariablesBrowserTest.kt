package com.fromwau.kern.env

import com.fromwau.kern.result.Err
import kotlin.test.Test
import kotlin.test.assertEquals

class VariablesBrowserTest {
    @Test
    fun `a browser has no variables`() {
        assertEquals(emptyMap(), SystemVariables.allOs())
        assertEquals(Err(VariableError.NotPresent), SystemVariables["PATH"])
    }

    @Test
    fun `a browser has no working directory`() {
        assertEquals(Err(WorkingDirectoryError.Unsupported), workingDirectoryHere())
    }
}
