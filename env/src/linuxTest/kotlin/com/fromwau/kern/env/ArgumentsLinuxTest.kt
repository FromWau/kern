package com.fromwau.kern.env

import com.fromwau.kern.result.Ok
import kotlin.test.Test
import kotlin.test.assertTrue

class ArgumentsLinuxTest {
    @Test
    fun `the arguments are the words Gradle started the test program with and not its path`() {
        val words = (arguments() as Ok).value
        assertTrue(words.isNotEmpty() && words.all { it.startsWith("--ktest_") }, "$words")
    }
}
