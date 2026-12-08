package com.fromwau.kern.text

import kotlin.test.Test
import kotlin.test.assertEquals

class NamesMingwTest {
    @Test
    fun `a backslash separates names on Windows`() = assertEquals(OneNameProblem.Separator, "a\\b".oneNameProblem())
}
