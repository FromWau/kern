@file:OptIn(InternalKernApi::class)

package com.fromwau.kern.env

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.fromSystemBytes
import com.fromwau.kern.path.toEscapedString
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.text.InternalKernApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class MapVariablesTest {
    @Test
    fun `a map holds exactly its variables`() {
        val variables = MapVariables(mapOf("LANG" to "de_AT.UTF-8", "EMPTY" to ""))

        assertEquals(Ok("de_AT.UTF-8"), variables["LANG"])
        assertEquals(Ok(""), variables["EMPTY"])
        assertEquals(Err(VariableError.NotPresent), variables["PATH"])
        assertEquals(
            mapOf(OsString("LANG") to OsString("de_AT.UTF-8"), OsString("EMPTY") to OsString("")),
            variables.allOs(),
        )
    }

    @Test
    fun `a map of system values answers a value that is not text as not text`() {
        // A lone surrogate is not text on any host; built from its code, as Kotlin/JS may write a literal one as `?`.
        val raw = OsString("a${Char(0xD800)}")
        val variables = MapVariables.ofOs(mapOf(OsString("RAW") to raw))

        assertEquals(raw, variables.getOs("RAW"))
        assertEquals(Err(VariableError.NotText(raw)), variables["RAW"])
    }

    @Test
    fun `an empty map has nothing set`() {
        assertEquals(emptyMap(), MapVariables().allOs())
    }

    @Test
    fun `a map whose variables are all text reads whole as text in its order`() {
        val variables = MapVariables(linkedMapOf("LANG" to "de_AT.UTF-8", "EMPTY" to "", "HOME" to "/home/a"))

        val all = variables.all()

        assertEquals(Ok(mapOf("LANG" to "de_AT.UTF-8", "EMPTY" to "", "HOME" to "/home/a")), all)
        assertEquals(listOf("LANG", "EMPTY", "HOME"), all.getOrNull()?.keys?.toList())
    }

    @Test
    fun `reading all as text fails on the first entry whose value is not UTF-8 and names it`() {
        val bad = OsString.fromSystemBytes(byteArrayOf('a'.code.toByte(), 0xFF.toByte()))
        val variables = MapVariables.ofOs(
            linkedMapOf(
                OsString("LANG") to OsString("C"),
                OsString("RAW") to bad,
                OsString("LATER") to OsString.fromSystemBytes(byteArrayOf(0xFE.toByte())),
            ),
        )

        assertEquals(Err(VariablesError.NotText(OsString("RAW"), bad)), variables.all())
    }

    @Test
    fun `reading all as text fails on an entry whose name is not text and names it`() {
        // A lone surrogate is not text on any host; built from its code, as Kotlin/JS may write a literal one as `?`.
        val name = OsString("KERN_${Char(0xD800)}")
        val variables = MapVariables.ofOs(linkedMapOf(OsString("LANG") to OsString("C"), name to OsString("value")))

        assertEquals(Err(VariablesError.NotText(name, OsString("value"))), variables.all())
    }

    @Test
    fun `a name or value that is not text prints escaped in the error`() {
        val value = OsString.fromSystemBytes(byteArrayOf(0xFF.toByte()))
        val error = VariablesError.NotText(OsString("RAW"), value)

        assertEquals("NotText(name=RAW, value=${value.toEscapedString()})", error.toString())
    }

    @Test
    fun `a value past 64 characters prints whole in the error`() {
        val value = "a".repeat(100) + Char(0xD800)
        val error = VariablesError.NotText(OsString("LONG"), OsString(value))

        assertEquals("NotText(name=LONG, value=${OsString(value).toEscapedString()})", error.toString())
    }

    @Test
    fun `two MapVariables of the same entries are equal and hash alike`() {
        val one = MapVariables(mapOf("LANG" to "de_AT.UTF-8", "HOME" to "/home/me"))
        val two = MapVariables(mapOf("HOME" to "/home/me", "LANG" to "de_AT.UTF-8"))

        assertEquals(one, two)
        assertEquals(one.hashCode(), two.hashCode())
    }

    @Test
    fun `MapVariables that differ in one value are not equal`() {
        assertNotEquals(MapVariables(mapOf("LANG" to "C")), MapVariables(mapOf("LANG" to "C.UTF-8")))
    }
}
