package com.fromwau.kern.env

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.fromSystemBytes
import kotlin.test.Test
import kotlin.test.assertEquals

class ArgumentsOfTest {
    private fun block(vararg words: String): ByteArray = words.joinToString("") { "$it\u0000" }.encodeToByteArray()

    private fun words(vararg words: String): List<OsString> = words.map(::OsString)

    @Test
    fun `each NUL-ended word is an argument and the program name is left out`() {
        assertEquals(words("a", "b c"), argumentsOf(block("prog", "a", "b c")))
    }

    @Test
    fun `an empty word stays a word`() {
        assertEquals(words("", "x"), argumentsOf(block("prog", "", "x")))
    }

    @Test
    fun `no words past the program name is no arguments`() {
        assertEquals(emptyList(), argumentsOf(block("prog")))
        assertEquals(emptyList(), argumentsOf(ByteArray(0)))
    }

    @Test
    fun `bytes after the last NUL are a word too`() {
        assertEquals(words("tail"), argumentsOf("prog\u0000tail".encodeToByteArray()))
    }

    @Test
    fun `a word that is not UTF-8 keeps its bytes`() {
        val word = "a".encodeToByteArray() + 0xFF.toByte() + "b".encodeToByteArray()
        val raw = "prog\u0000".encodeToByteArray() + word + 0

        assertEquals(listOf(OsString.fromSystemBytes(word)), argumentsOf(raw))
    }
}
