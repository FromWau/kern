package com.fromwau.kern.terminal

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class EscapeControlsTest {

    @Test
    fun `text is escaped as GNU ls escape style escapes a name`() {
        for (row in gnu) {
            val escape = row.escape ?: continue
            assertEquals(escape, row.name.escapeControls(), row.name)
        }
    }

    @Test
    fun `a space stays a space where GNU escape style writes a backslash before it`() {
        assertEquals("no key \"a b\" at .a", "no key \"a b\" at .a".escapeControls())
        assertEquals("a \\\\ b", "a \\ b".escapeControls())
    }

    @Test
    fun `a C1 control is escaped as its UTF-8 bytes`() {
        assertEquals("X\\302\\2332J\\302\\205", "X\u009B2J\u0085".escapeControls())
    }

    @Test
    fun `a line break and a tab are escaped unless the layout is kept`() {
        assertEquals("a\\nb\\tc", "a\nb\tc".escapeControls())
        assertEquals("a\nb\tc", "a\nb\tc".escapeControls(keepLayout = true))
        assertEquals("a\n\\033b\\r", "a\n\u001Bb\r".escapeControls(keepLayout = true))
    }

    @Test
    fun `an escaped character and the same text typed out look different`() {
        assertEquals("\\033", "\u001B".escapeControls())
        assertEquals("\\\\033", "\\033".escapeControls())
    }

    @Test
    fun `text with nothing to escape comes back as it is`() {
        val text = "café ü \u00A0 ✓ 'quoted' \"a\" \u202E"
        assertSame(text, text.escapeControls())
        val pairs = "\uD83D\uDE00 first\n\tthen"
        assertSame(pairs, pairs.escapeControls(keepLayout = true))
    }

    @Test
    fun `any text is escaped code point by code point and comes back as it is only when none needs it`() {
        val random = Random(7)
        repeat(3_000) {
            val text = List(random.nextInt(9)) { random.piece() }.joinToString("")
            for (keepLayout in listOf(false, true)) {
                val expected = text.escapedByPoint(keepLayout)
                val escaped = text.escapeControls(keepLayout)
                assertEquals(expected, escaped, text.map { it.code.toString(16) }.toString())
                if (expected == text) assertSame(text, escaped)
            }
        }
    }

    /** ASCII, controls, C1 codes, a backslash, whole and lone surrogates, noncharacters, or any other character. */
    private fun Random.piece(): String = when (nextInt(8)) {
        0 -> nextInt(0x20).toChar().toString()
        1 -> nextInt(0x7E, 0xA1).toChar().toString()
        2 -> "\\"
        3 -> nextInt(0xD800, 0xE000).toChar().toString()
        4 -> "${nextInt(0xD800, 0xDC00).toChar()}${nextInt(0xDC00, 0xE000).toChar()}"
        5 -> listOf("\u2028", "\u2029", "\uFDD0", "\uFFFF", "\uDBFF\uDFFE", "\n", "\t").random(this)
        6 -> nextInt(0x10000).toChar().toString()
        else -> nextInt(0x20, 0x7F).toChar().toString()
    }

    /** What [escapeControls] documents, written out one code point at a time. */
    private fun String.escapedByPoint(keepLayout: Boolean): String {
        var index = 0
        val out = StringBuilder()
        while (index < length) {
            val isPair = this[index].isHighSurrogate() && index + 1 < length && this[index + 1].isLowSurrogate()
            val point = substring(index, index + if (isPair) 2 else 1)
            index += point.length
            out.append(point.escapedPoint(isPair, keepLayout))
        }
        return out.toString()
    }

    private fun String.escapedPoint(isPair: Boolean, keepLayout: Boolean): String {
        val letters = mapOf(7 to 'a', 8 to 'b', 9 to 't', 10 to 'n', 11 to 'v', 12 to 'f', 13 to 'r')
        val code = first().code
        val prints = when {
            isPair -> (last().code and 0x3FE) != 0x3FE || (code and 0x3F) != 0x3F
            else -> first().category !in unprintable && code !in 0xFDD0..0xFDEF && code < 0xFFFE
        }
        return when {
            this == "\\" -> "\\\\"
            prints || (keepLayout && (this == "\n" || this == "\t")) -> this
            code in letters -> "\\${letters[code]}"
            else -> {
                val bytes = if (isPair || !first().isSurrogate()) {
                    encodeToByteArray()
                } else {
                    byteArrayOf(0xED.toByte(), (0x80 or (code shr 6 and 0x3F)).toByte(), (0x80 or (code and 0x3F)).toByte())
                }
                bytes.joinToString("") { byte ->
                    "\\" + (byte.toInt() and 0xFF).toString(8).padStart(3, '0')
                }
            }
        }
    }

    private val unprintable = setOf(
        CharCategory.CONTROL,
        CharCategory.LINE_SEPARATOR,
        CharCategory.PARAGRAPH_SEPARATOR,
        CharCategory.SURROGATE,
        CharCategory.UNASSIGNED,
    )
}
