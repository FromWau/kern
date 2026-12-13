package com.fromwau.kern.env

import kotlin.test.Test
import kotlin.test.assertEquals

class ArgumentsOfTest {
    private fun block(vararg words: String): ByteArray = words.joinToString("") { "$it\u0000" }.encodeToByteArray()

    @Test
    fun `each NUL-ended word is an argument and the program name is left out`() {
        assertEquals(listOf("a", "b c"), argumentsOf(block("prog", "a", "b c")))
    }

    @Test
    fun `an empty word stays a word`() {
        assertEquals(listOf("", "x"), argumentsOf(block("prog", "", "x")))
    }

    @Test
    fun `no words past the program name is no arguments`() {
        assertEquals(emptyList(), argumentsOf(block("prog")))
        assertEquals(emptyList(), argumentsOf(ByteArray(0)))
    }

    @Test
    fun `bytes after the last NUL are a word too`() {
        assertEquals(listOf("tail"), argumentsOf("prog\u0000tail".encodeToByteArray()))
    }

    @Test
    fun `a word that is not UTF-8 reads with the replacement character in place of the bad sequence`() {
        val raw = "prog\u0000a".encodeToByteArray() + 0xFF.toByte() + "b\u0000".encodeToByteArray()
        assertEquals(listOf("a�b"), argumentsOf(raw))
    }
}
