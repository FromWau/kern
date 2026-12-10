package com.fromwau.kern.env

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class EntriesTest {
    @Test
    fun `an entry splits at its first equals sign and the first of a name set twice counts`() {
        val variables = LinkedHashMap<String, String>()
        listOf("A=1", "B=x=y", "EMPTY=", "A=2").forEach(variables::putEntry)

        assertEquals(mapOf("A" to "1", "B" to "x=y", "EMPTY" to ""), variables)
    }

    @Test
    fun `an entry without a name is skipped as the hidden drive entries of Windows are`() {
        val variables = LinkedHashMap<String, String>()
        listOf("=C:=C:\\work", "=x", "no equals sign", "PATH=/bin").forEach(variables::putEntry)

        assertEquals(mapOf("PATH" to "/bin"), variables)
    }

    @Test
    fun `an encoded surrogate in a value reads as one replacement character per byte as every kern module reads it`() {
        val variables = LinkedHashMap<String, String>()
        val surrogate = byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte())
        variables.putEntry("A=".encodeToByteArray() + surrogate + "b".encodeToByteArray())

        assertEquals(mapOf("A" to "\uFFFD\uFFFD\uFFFDb"), variables)
    }

    @Test
    fun `a block splits at each NUL into its named entries and drops what follows the last NUL`() {
        val block = "A=1\u0000=C:=C:\\work\u0000B=x=y\u0000EMPTY=\u0000no equals sign\u0000TAIL=cut".encodeToByteArray()

        val entries = entriesOf(block).map { it.name.decodeToString() to it.value.decodeToString() }

        assertEquals(listOf("A" to "1", "B" to "x=y", "EMPTY" to ""), entries)
    }

    // Built from codes: Kotlin/JS may write a lone surrogate in a string literal into its output as `?`.
    @Test
    fun `a name with an unpaired surrogate cannot name a variable`() {
        val high = Char(0xD800)
        val low = Char(0xDC00)
        assertEquals(
            listOf(false, false, true),
            listOf(isVariableName("A$high"), isVariableName("${low}B"), isVariableName("A$high$low")),
        )
    }

    @Test
    fun `named drops the names get never reads and hands back a map without any as it is`() {
        val clean = mapOf("A" to "1", "B" to "2")
        val withRefused = mapOf("=C:" to "C:\\work", "A" to "1", "" to "x", "N\u0000UL" to "y")

        assertSame(clean, clean.named())
        assertEquals(mapOf("A" to "1"), withRefused.named())
    }
}
