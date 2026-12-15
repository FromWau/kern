package com.fromwau.kern.path

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SystemFormsTest {
    private fun bytes(vararg units: Int): ByteArray = ByteArray(units.size) { units[it].toByte() }

    @Test
    fun `a C string is the units and one NUL`() {
        assertContentEquals(bytes(0x61, 0x2F, 0x2E, 0x2F, 0x62, 0x00), Path("a/./b").toCBytesOrNull())
        assertContentEquals(bytes(0x00), Path("").toCBytesOrNull())
    }

    @Test
    fun `a path holding a NUL has no C string`() = assertNull(Path("a\u0000b").toCBytesOrNull())

    @Test
    fun `a name is a C string of its units and one NUL`() {
        assertContentEquals(bytes(0x61, 0xFF, 0x00), OsString.fromSystemBytes(bytes(0x61, 0xFF)).toCBytesOrNull())
        assertContentEquals(bytes(0x00), OsString("").toCBytesOrNull())
    }

    @Test
    fun `a name holding a NUL has no C string`() = assertNull(OsString("a\u0000b").toCBytesOrNull())

    @Test
    fun `the encoded bytes are a copy`() {
        val path = Path("ab")
        path.encodedBytes()[0] = 0x7A

        assertContentEquals(bytes(0x61, 0x62), path.encodedBytes())
    }

    @Test
    fun `the UTF-16 text of a Windows path keeps a lone surrogate`() {
        val text = "C:\\x" + Char(0xD800) + "y"
        val path = Path(text, Flavour.Windows)

        assertEquals(text, path.toWideString())
        assertContentEquals(path.encodedBytes(), Path(path.toWideString(), Flavour.Windows).encodedBytes())
        assertEquals("😀", OsString("😀").toWideString())
    }

    @Test
    fun `a Windows path from text with a lone surrogate is taken`() {
        assertFalse(Path("C:\\x" + Char(0xD800), Flavour.Windows).isRefusedAsNotWtf8())
    }

    @Test
    fun `a Windows path holding a byte outside UTF-8 is refused as not WTF-8`() {
        assertTrue(Path(OsString.fromSystemBytes(bytes(0x63, 0x61, 0x66, 0xE9)), Flavour.Windows).isRefusedAsNotWtf8())
    }

    @Test
    fun `a Windows path holding a pair as two halves is refused as not WTF-8`() {
        val halves = OsString.fromSystemBytes(bytes(0x61, 0xED, 0xA0, 0x80, 0xED, 0xB0, 0x80))

        assertTrue(Path(halves, Flavour.Windows).isRefusedAsNotWtf8())
    }

    @Test
    fun `a POSIX path holding a byte outside UTF-8 is taken`() {
        assertFalse(Path(OsString.fromSystemBytes(bytes(0x63, 0x61, 0x66, 0xE9)), Flavour.Posix).isRefusedAsNotWtf8())
    }

    @Test
    fun `a name is refused as not WTF-8 on Windows only`() {
        val name = OsString.fromSystemBytes(bytes(0x63, 0x61, 0x66, 0xE9))

        assertTrue(name.isRefusedAsNotWtf8(Flavour.Windows))
        assertFalse(name.isRefusedAsNotWtf8(Flavour.Posix))
    }

    @Test
    fun `an error prints a path that is not text escaped`() {
        val name = bytes(0x2F, 0x74, 0x6D, 0x70, 0x2F, 0x63, 0x61, 0x66, 0xE9, 0x2E, 0x74, 0x78, 0x74)
        val path = Path(osStringOrNull(name, Flavour.Posix)!!, Flavour.Posix)

        assertEquals("/tmp/caf\\xE9.txt", path.toEscapedString())
    }

    @Test
    fun `an error prints a Windows path with a lone surrogate escaped`() {
        val path = Path("C:\\x" + Char(0xD800), Flavour.Windows)

        assertEquals("C:\\\\x\\u{d800}", path.toEscapedString())
    }
}
