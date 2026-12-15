package com.fromwau.kern.env.test

import com.fromwau.kern.env.Variables
import com.fromwau.kern.result.getOrNull
import kotlin.test.Test
import kotlin.test.assertEquals

// The README's example, run so it keeps matching the API.
class ReadmeSnippets {
    private fun locale(variables: Variables): String? =
        variables["LC_ALL"].getOrNull() ?: variables["LANG"].getOrNull()

    @Test
    fun `the locale comes from LANG when LC_ALL is not set`() {
        assertEquals("de_AT.UTF-8", locale(FakeVariables(mapOf("LANG" to "de_AT.UTF-8"))))
    }
}
