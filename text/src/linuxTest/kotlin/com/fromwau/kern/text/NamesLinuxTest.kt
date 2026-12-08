package com.fromwau.kern.text

import kotlin.test.Test
import kotlin.test.assertNull

class NamesLinuxTest {
    @Test
    fun `a backslash is part of a name on Linux`() = assertNull("a\\b".oneNameProblem())
}
