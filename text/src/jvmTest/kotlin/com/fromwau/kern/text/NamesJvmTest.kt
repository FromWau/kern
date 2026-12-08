package com.fromwau.kern.text

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class NamesJvmTest {
    @Test
    fun `a backslash separates names on the JVM only where the system separates with it`() {
        val expected = if (File.separatorChar == '\\') OneNameProblem.Separator else null
        assertEquals(expected, "a\\b".oneNameProblem())
    }
}
