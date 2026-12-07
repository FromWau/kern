package com.fromwau.kern.text

import kotlin.test.Test
import kotlin.test.assertEquals

// Surrogates are built from codes: Kotlin/JS writes a lone surrogate in a string literal into its output as `?`.
class CutsTest {
    private val high = Char(0xD83D)
    private val low = Char(0xDE00)

    @Test
    fun `a text no longer than the limit is taken whole`() =
        assertEquals(listOf("", "abc"), listOf("", "abc").map { it.takeWhole(3) })

    @Test
    fun `a longer text is cut at the limit`() = assertEquals("ab", "abcd".takeWhole(2))

    @Test
    fun `a cut that would split a pair ends before it`() = assertEquals("a", "a$high${low}b".takeWhole(2))

    @Test
    fun `a cut just past a pair keeps it`() = assertEquals("a$high$low", "a$high${low}b".takeWhole(3))

    @Test
    fun `a high surrogate the cut would end on is left out even when unpaired`() =
        assertEquals("a", "a${high}b".takeWhole(2))

    @Test
    fun `nothing is taken for a limit of zero`() = assertEquals("", "abc".takeWhole(0))

    @Test
    fun `UTF-8 bytes are taken up to the limit`() =
        assertEquals(listOf("", "a", "a", "aé"), (0..3).map { "aé".takeUtf8Bytes(it) })

    @Test
    fun `a character that would pass the byte limit is left out whole`() =
        assertEquals(listOf("a", "a", "a", "a$high$low"), (1..4).map { "a$high$low".takeUtf8Bytes(it + 1) })

    @Test
    fun `a lone surrogate counts the three bytes of its replacement character`() =
        assertEquals(listOf("a", "a$high"), listOf(3, 4).map { "a${high}b".takeUtf8Bytes(it) })
}
