package com.fromwau.kern.crash.screen

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TextBlocksTest {
    @Test
    fun `a short text is one block without its last line break`() {
        assertEquals(listOf("one\n\ntwo"), "one\n\ntwo\n".textBlocks())
    }

    @Test
    fun `an empty text is one empty block`() {
        assertEquals(listOf(""), "".textBlocks())
    }

    @Test
    fun `many lines come back whole and in order`() {
        val text = List(1_000) { line -> if (line % 7 == 0) "" else "line $line" }.joinToString("\n")

        val blocks = text.textBlocks()

        assertEquals(text, blocks.joinToString("\n"))
        assertEquals(1_000 / MAX_BLOCK_LINES, blocks.size)
    }

    @Test
    fun `long lines make blocks of fewer lines`() {
        val text = List(10) { "x".repeat(MAX_BLOCK_CHARS / 2) }.joinToString("\n")

        val blocks = text.textBlocks()

        assertEquals(text, blocks.joinToString("\n"))
        assertTrue(blocks.all { it.length <= MAX_BLOCK_CHARS })
    }

    @Test
    fun `a line longer than a block is cut beside a surrogate pair`() {
        val line = "x" + "\uD83D\uDE00".repeat(MAX_BLOCK_CHARS)

        val blocks = line.textBlocks()

        assertEquals(line, blocks.joinToString(""))
        assertTrue(blocks.all { it.length <= MAX_BLOCK_CHARS && !it.last().isHighSurrogate() })
    }
}
