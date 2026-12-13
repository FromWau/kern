package com.fromwau.kern.env

import com.fromwau.kern.result.Err
import kotlin.test.Test
import kotlin.test.assertEquals

class ArgumentsJvmTest {
    @Test
    fun `the JVM hands the arguments to main alone`() {
        assertEquals(Err(ArgumentsError.Unsupported), arguments())
    }
}
