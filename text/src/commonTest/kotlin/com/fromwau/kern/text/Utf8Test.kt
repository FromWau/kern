package com.fromwau.kern.text

import kotlin.test.Test
import kotlin.test.assertEquals

class Utf8Test {
    @Test
    fun `an encoded surrogate decodes to one U+FFFD per byte on every platform`() = assertEquals(
        "a���b",
        byteArrayOf(0x61, 0xED.toByte(), 0xA0.toByte(), 0x80.toByte(), 0x62).decodeUtf8(),
    )

    @Test
    fun `a range decodes only its own bytes and an unfinished character at its end is U+FFFD`() = assertEquals(
        "é�",
        byteArrayOf(0x78, 0xC3.toByte(), 0xA9.toByte(), 0xC3.toByte(), 0xA9.toByte()).decodeUtf8(1, 4),
    )

    // Built from codes: Kotlin/JS writes a lone surrogate in a string literal into its output as `?`.
    @Test
    fun `an unpaired surrogate becomes U+FFFD and a pair stays`() {
        val high = Char(0xD800)
        val low = Char(0xDC00)
        assertEquals(
            listOf("a�b", "�", "�x", "$high$low", "plain"),
            listOf("a${high}b", "$low", "${low}x", "$high$low", "plain").map { it.wellFormed() },
        )
    }
}
