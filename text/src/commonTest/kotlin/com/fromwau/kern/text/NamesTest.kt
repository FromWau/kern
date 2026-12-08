package com.fromwau.kern.text

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NamesTest {
    @Test
    fun `each problem of one name is found and a plain name has none`() {
        val high = Char(0xD800)
        assertEquals(
            listOf(
                OneNameProblem.Nul,
                OneNameProblem.Empty,
                OneNameProblem.Dot,
                OneNameProblem.DotDot,
                OneNameProblem.Separator,
                OneNameProblem.UnpairedSurrogate,
                OneNameProblem.TooLong,
                null,
            ),
            listOf("a\u0000b", "", ".", "..", "a/b", "a$high", "a".repeat(256), "a".repeat(255))
                .map { it.oneNameProblem() },
        )
    }

    @Test
    fun `a NUL is found ahead of every other problem`() = assertEquals(OneNameProblem.Nul, "/\u0000".oneNameProblem())

    @Test
    fun `a name of only whitespace is one name`() {
        assertNull(" ".oneNameProblem())
        assertNull(" \t".oneNameProblem())
    }

    @Test
    fun `a backslash is a Separator only where it separates names`() {
        val expected = if (backslashSeparates) OneNameProblem.Separator else null

        assertEquals(expected, "a\\b".oneNameProblem())
        assertEquals(expected, "\\".oneNameProblem())
    }
}
