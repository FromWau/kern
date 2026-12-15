package com.fromwau.kern.path

import kotlin.test.Test
import kotlin.test.assertEquals

class ErrorPrintsTest {
    @Test
    fun `a name up to 64 characters prints whole`() {
        val name = OsString("a".repeat(64))

        assertEquals("a".repeat(64), name.cutToPrint(Flavour.Posix))
    }

    @Test
    fun `a cut landing inside a byte escape ends before it`() {
        val name = OsString.fromSystemBytes("a".repeat(63).encodeToByteArray() + 0xE9.toByte())

        assertEquals("${"a".repeat(63)}... (64 bytes)", name.cutToPrint(Flavour.Posix))
    }

    @Test
    fun `a cut landing inside a surrogate escape on Windows ends before it`() {
        val name = OsString("a".repeat(60) + Char(0xD800))

        assertEquals("${"a".repeat(60)}... (63 bytes)", name.cutToPrint(Flavour.Windows))
    }

    @Test
    fun `a cut landing between a doubled backslash ends before it`() {
        val name = OsString("a".repeat(63) + "\\b")

        assertEquals("${"a".repeat(63)}... (65 bytes)", name.cutToPrint(Flavour.Posix))
    }

    @Test
    fun `a cut after a whole escape keeps it`() {
        val units = "a".repeat(60).encodeToByteArray() + 0xE9.toByte() + "bc".encodeToByteArray()
        val name = OsString.fromSystemBytes(units)

        assertEquals("${"a".repeat(60)}\\xE9... (63 bytes)", name.cutToPrint(Flavour.Posix))
    }
}
