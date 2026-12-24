package com.fromwau.kern.terminal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class StyleTest {

    @Test
    fun `styles are equal whatever the order and repetition of their parts`() {
        assertEquals(bold + red, red + bold)
        assertEquals((bold + red).hashCode(), (red + bold).hashCode())
        assertEquals(red, red + red)
        assertEquals(red, plain + red)
        assertNotEquals(red, bold)
    }

    @Test
    fun `a style is named after its parts`() {
        assertEquals("bold+red", (red + bold).toString())
        assertEquals("red", red.toString())
        assertEquals("plain", plain.toString())
    }
}
