package com.fromwau.kern.text

import kotlin.test.Test
import kotlin.test.assertEquals

class Utf8Test {
    @Test
    fun `an encoded surrogate decodes to one replacement character per byte on every platform`() = assertEquals(
        "a���b",
        byteArrayOf(0x61, 0xED.toByte(), 0xA0.toByte(), 0x80.toByte(), 0x62).decodeUtf8(),
    )

    @Test
    fun `a range decodes only its own bytes and an unfinished character at its end is replaced`() = assertEquals(
        "é�",
        byteArrayOf(0x78, 0xC3.toByte(), 0xA9.toByte(), 0xC3.toByte(), 0xA9.toByte()).decodeUtf8(1, 4),
    )

    // Built from codes: Kotlin/JS writes a lone surrogate in a string literal into its output as `?`.
    @Test
    fun `an unpaired surrogate becomes a replacement character and a pair stays`() {
        val high = Char(0xD800)
        val low = Char(0xDC00)
        assertEquals(
            listOf("a�b", "�", "�x", "$high$low", "plain"),
            listOf("a${high}b", "$low", "${low}x", "$high$low", "plain").map { it.wellFormed() },
        )
    }

    @Test
    fun `a lone surrogate encodes as the bytes of the replacement character on every platform`() {
        val high = Char(0xD800)

        assertEquals(listOf(0x61, 0xEF, 0xBF, 0xBD), "a$high".encodeUtf8().map { it.toInt() and 0xFF })
    }

    @Test
    fun `the UTF-8 size counts what encodeUtf8 writes`() {
        val high = Char(0xD800)
        val texts = listOf("", "abc", "\u00E9", "\u65E5", "\uD83D\uDE00", "a$high", "${high}b$high")

        assertEquals(texts.map { it.encodeUtf8().size }, texts.map { it.utf8Size() })
        assertEquals(listOf(0, 3, 2, 3, 4, 4, 7), texts.map { it.utf8Size() })
    }

    @Test
    fun `a lone surrogate can be replaced by any text`() {
        val low = Char(0xDC00)

        assertEquals("a<dc00>b\uD83D\uDE00", "a${low}b\uD83D\uDE00".wellFormed { "<${it.code.toString(16)}>" })
    }
}
