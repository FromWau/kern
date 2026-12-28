package com.fromwau.kern.logger

import kotlin.test.Test
import kotlin.test.assertEquals

class ConstructorsJvmTest {
    @Test
    fun `Logger has no public constructor but the one taking no arguments`() {
        val constructors = Logger::class.java.constructors.filterNot { it.isSynthetic }

        assertEquals(listOf(emptyList()), constructors.map { it.parameterTypes.toList() })
    }
}
