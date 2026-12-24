package com.fromwau.kern.text

import kotlin.test.Test
import kotlin.test.assertEquals

class Utf8Test {
    private val encodedHigh = byteArrayOf(0x61, 0xED.toByte(), 0xA0.toByte(), 0x80.toByte(), 0x62)

    @Test
    fun `an encoded surrogate decodes to that surrogate on every platform`() =
        assertEquals("a${Char(0xD800)}b", encodedHigh.decodeUtf8())

    @Test
    fun `an encoded surrogate is one replacement character per byte where none is kept`() =
        assertEquals("a���b", encodedHigh.decodeUtf8(keepsSurrogates = false))

    @Test
    fun `any text comes back from its bytes as it was`() {
        val halves = listOf(Char(0xD800), Char(0xDBFF), Char(0xDC00), Char(0xDFFF))
        val pieces = halves.map { it.toString() } + listOf("a", "\u00E9", "\u65E5", "\uD83D\uDE00", "\uFFFD")

        for (first in pieces) for (second in pieces) for (third in pieces) {
            val text = first + second + third
            assertEquals(text, text.encodeUtf8().decodeUtf8())
        }
    }

    @Test
    fun `two halves of a pair written apart read as the pair`() =
        assertEquals("\uD83D\uDE00", (Char(0xD83D).toString().encodeUtf8() + Char(0xDE00).toString().encodeUtf8()).decodeUtf8())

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
    fun `a lone surrogate encodes as its own three bytes on every platform`() {
        val high = Char(0xD800)

        assertEquals(listOf(0x61, 0xED, 0xA0, 0x80), "a$high".encodeUtf8().map { it.toInt() and 0xFF })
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
