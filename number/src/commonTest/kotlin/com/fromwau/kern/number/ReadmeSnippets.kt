package com.fromwau.kern.number

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

// The README's quick start, run so its answers keep matching.
class ReadmeSnippets {
    @Test
    fun `the quick start reads two hex floats and refuses one`() {
        assertEquals(3.0, "1.8p1".hexFloatToDoubleOrNull())
        assertEquals(26.0, "1A".hexFloatToDoubleOrNull())
        assertNull("1p".hexFloatToDoubleOrNull())
    }
}
