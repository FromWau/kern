package com.fromwau.kern.env

import com.fromwau.kern.result.Ok
import kotlin.test.Test
import kotlin.test.assertTrue

class ArgumentsWasiTest {
    @Test
    fun `under the Kotlin test runner the program path comes first and then the test filters`() {
        val words = (arguments() as Ok).value
        assertTrue(words.isNotEmpty(), "$words")
        // Kotlin's test runner passes no words, or --include and --exclude each followed by its pattern.
        val filters = words.drop(1).chunked(2).all { it.size == 2 && it[0] in setOf("--include", "--exclude") }
        assertTrue(filters, "$words")
    }
}
