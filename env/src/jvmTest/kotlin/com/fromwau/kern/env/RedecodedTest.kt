package com.fromwau.kern.env

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.fromSystemBytes
import kotlin.test.Test
import kotlin.test.assertEquals

class RedecodedTest {
    private val ascii = Charsets.US_ASCII

    /** NAME=value entries ending in NUL, as /proc/self/environ holds them. */
    private fun environ(vararg entries: String): ByteArray =
        entries.joinToString("") { "$it\u0000" }.encodeToByteArray()

    private fun variables(vararg entries: Pair<String, String>): Map<OsString, OsString> =
        entries.associate { OsString(it.first) to OsString(it.second) }

    @Test
    fun `a value the JDK read with its locale is kept as the bytes the process started with`() {
        val fromJdk = mapOf("A" to String("kü".encodeToByteArray(), ascii))

        assertEquals(variables("A" to "kü"), redecoded(fromJdk, environ("A=kü"), listOf(ascii)))
    }

    @Test
    fun `a value that is not UTF-8 keeps its bytes`() {
        val value = byteArrayOf('a'.code.toByte(), 0xFF.toByte())
        val raw = "A=".encodeToByteArray() + value + 0
        val fromJdk = mapOf("A" to String(value, ascii))

        assertEquals(mapOf(OsString("A") to OsString.fromSystemBytes(value)), redecoded(fromJdk, raw, listOf(ascii)))
    }

    @Test
    fun `a value a host changed before the JVM started keeps the JDK's reading`() {
        val fromJdk = mapOf("A" to "changed", "B" to "only in the JVM")

        assertEquals(
            variables("A" to "changed", "B" to "only in the JVM"),
            redecoded(fromJdk, environ("A=original"), listOf(ascii)),
        )
    }

    @Test
    fun `a name a JDK before 19 decoded with its default charset is still found`() {
        // Such a JDK decoded with file.encoding, here ISO-8859-1, while its locale says UTF-8.
        val latin1 = Charsets.ISO_8859_1
        val name = String("K\u00dc".encodeToByteArray(), latin1)
        val fromJdk = mapOf(name to String("w\u00e4rt".encodeToByteArray(), latin1))

        val redecoded = redecoded(fromJdk, environ("K\u00dc=w\u00e4rt"), listOf(Charsets.UTF_8, latin1))

        assertEquals(listOf(OsString("w\u00e4rt")), redecoded.values.toList())
    }

    @Test
    fun `a name the JDK read with its locale is kept as its bytes whether it is UTF-8 or not`() {
        val notUtf8 = byteArrayOf('L'.code.toByte(), 0xFF.toByte())
        val raw = environ("K\u00fc=1") + notUtf8 + "=2\u0000".encodeToByteArray()
        val fromJdk = mapOf(
            String("K\u00fc".encodeToByteArray(), ascii) to "1",
            String(notUtf8, ascii) to "2",
        )

        assertEquals(
            mapOf(OsString("K\u00fc") to OsString("1"), OsString.fromSystemBytes(notUtf8) to OsString("2")),
            redecoded(fromJdk, raw, listOf(ascii)),
        )
    }

    @Test
    fun `two names the JDK reads alike stay two`() {
        // The JDK read both as X followed by two U+FFFD, so its map holds one of them.
        val fromJdk = mapOf(String("X\u00c9".encodeToByteArray(), ascii) to "1")

        val redecoded = redecoded(fromJdk, environ("X\u00c9=1", "X\u00dc=2"), listOf(ascii))

        assertEquals(variables("X\u00c9" to "1", "X\u00dc" to "2"), redecoded)
    }

    @Test
    fun `a variable a host removed before the JVM started stays removed`() {
        assertEquals(variables("A" to "1"), redecoded(mapOf("A" to "1"), environ("A=1", "GONE=x"), listOf(ascii)))
    }

    @Test
    fun `a changed value whose name is not UTF-8 keeps the name's bytes and the JDK's value`() {
        val notUtf8 = byteArrayOf('L'.code.toByte(), 0xFF.toByte())
        val raw = notUtf8 + "=old\u0000".encodeToByteArray()

        assertEquals(
            mapOf(OsString.fromSystemBytes(notUtf8) to OsString("new")),
            redecoded(mapOf(String(notUtf8, ascii) to "new"), raw, listOf(ascii)),
        )
    }
}
