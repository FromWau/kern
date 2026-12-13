package com.fromwau.kern.env

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.map
import kotlin.test.Test
import kotlin.test.assertEquals

class ArgumentsNodeTest {
    @Test
    fun `the arguments are the process argv of Node after the Node and script paths`() {
        assertEquals(Ok(nodeArguments()), arguments().map { it.joinToString("\n") })
    }
}

// Kotlin's JS test runner may hand Node fewer than two words, so slice rather than count.
private fun nodeArguments(): String = js("process.argv.slice(2).join('\\n')")
