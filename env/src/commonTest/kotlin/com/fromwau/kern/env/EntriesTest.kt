package com.fromwau.kern.env

import kotlin.test.Test
import kotlin.test.assertEquals

class EntriesTest {
    @Test
    fun `an entry splits at its first equals sign and the first of a name set twice counts`() {
        val variables = LinkedHashMap<String, String>()
        listOf("A=1", "B=x=y", "EMPTY=", "A=2").forEach(variables::putEntry)

        assertEquals(mapOf("A" to "1", "B" to "x=y", "EMPTY" to ""), variables)
    }

    @Test
    fun `an entry without a name is skipped as Windows' hidden drive entries are`() {
        val variables = LinkedHashMap<String, String>()
        listOf("=C:=C:\\work", "=x", "no equals sign", "PATH=/bin").forEach(variables::putEntry)

        assertEquals(mapOf("PATH" to "/bin"), variables)
    }

    @Test
    fun `an encoded surrogate in a value reads as one U+FFFD per byte as every kern module reads it`() {
        val variables = LinkedHashMap<String, String>()
        val surrogate = byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte())
        variables.putEntry("A=".encodeToByteArray() + surrogate + "b".encodeToByteArray())

        assertEquals(mapOf("A" to "\uFFFD\uFFFD\uFFFDb"), variables)
    }

    @Test
    fun `a name with an unpaired surrogate cannot name a variable`() {
        assertEquals(
            listOf(false, false, true),
            listOf(isVariableName("A\uD800"), isVariableName("\uDC00B"), isVariableName("A\uD83D\uDE00")),
        )
    }
}
