package com.fromwau.kern.env

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.fromSystemBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class EntriesTest {
    private fun variables(vararg entries: Pair<String, String>): Map<OsString, OsString> =
        entries.associate { OsString(it.first) to OsString(it.second) }

    @Test
    fun `an entry splits at its first equals sign and the first of a name set twice counts`() {
        val variables = LinkedHashMap<OsString, OsString>()
        listOf("A=1", "B=x=y", "EMPTY=", "A=2").forEach(variables::putEntry)

        assertEquals(variables("A" to "1", "B" to "x=y", "EMPTY" to ""), variables)
    }

    @Test
    fun `an entry without a name is skipped as the hidden drive entries of Windows are`() {
        val variables = LinkedHashMap<OsString, OsString>()
        listOf("=C:=C:\\work", "=x", "no equals sign", "PATH=/bin").forEach(variables::putEntry)

        assertEquals(variables("PATH" to "/bin"), variables)
    }

    @Test
    fun `an entry as bytes keeps its name and value as those bytes`() {
        val variables = LinkedHashMap<OsString, OsString>()
        val name = byteArrayOf('K'.code.toByte(), 0xE9.toByte())
        val value = byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte(), 'b'.code.toByte())
        variables.putEntry(name + '='.code.toByte() + value)

        assertEquals(mapOf(OsString.fromSystemBytes(name) to OsString.fromSystemBytes(value)), variables)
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
            listOf(NameProblem.UnpairedSurrogate, NameProblem.UnpairedSurrogate, null),
            listOf(nameProblemOf("A$high"), nameProblemOf("${low}B"), nameProblemOf("A$high$low")),
        )
    }

    @Test
    fun `named drops the names no lookup reads and keeps a map without any as it is`() {
        val clean = variables("A" to "1", "B" to "2")
        val withRefused = variables("=C:" to "C:\\work", "A" to "1", "" to "x", "N\u0000UL" to "y")

        assertEquals(clean, clean.named())
        assertEquals(variables("A" to "1"), withRefused.named())
    }

    @Test
    fun `named hands back a map no one can change whether it dropped a name or not`() {
        for (variables in listOf(variables("A" to "1"), variables("=C:" to "C:\\work", "A" to "1"))) {
            val named = variables.named()

            assertFailsWith<RuntimeException> {
                (named as MutableMap<OsString, OsString>)[OsString("B")] = OsString("2")
            }
            assertEquals(variables("A" to "1"), named)
        }
    }
}
