package com.fromwau.kern.text

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SeparatorsWebTest {
    @Test
    fun `Node on Windows separates names at a backslash`() {
        assertTrue(separatesAtBackslash("win32"))
    }

    @Test
    fun `Node on Linux and macOS and a browser do not`() {
        assertFalse(separatesAtBackslash("linux"))
        assertFalse(separatesAtBackslash("darwin"))
        assertFalse(separatesAtBackslash(null))
    }
}
