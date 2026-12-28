package com.fromwau.kern.path

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OsStringTest {
    private fun bytes(vararg units: Int): ByteArray = ByteArray(units.size) { units[it].toByte() }

    // Built from codes: Kotlin/JS writes a lone surrogate in a string literal into its output as `?`.
    private fun text(vararg codes: Int): String = codes.joinToString("") { Char(it).toString() }

    private fun posix(vararg units: Int): OsString = osStringOrNull(bytes(*units), Flavour.Posix)!!

    private fun windows(vararg units: Int): OsString = osStringOrNull(bytes(*units), Flavour.Windows)!!

    private val replacement = text(0xFFFD)

    @Test
    fun `a lone surrogate encodes as its three byte form and a pair as four bytes`() = assertEquals(
        listOf(
            bytes(0x78, 0xED, 0xA0, 0x80, 0x79).toList(),
            bytes(0xF0, 0x9F, 0x98, 0x80).toList(),
            bytes(0xED, 0xAF, 0xBF, 0xED, 0xA0, 0x80).toList(),
        ),
        listOf(text(0x78, 0xD800, 0x79), text(0xD83D, 0xDE00), text(0xDBFF, 0xD800)).map { it.toUnits().toList() },
    )

    @Test
    fun `different strings never encode to one name`() {
        val texts = listOf(
            "",
            "x",
            "?",
            replacement,
            text(0xD800),
            text(0xDC00),
            text(0xD800, 0xDC00),
            text(0xDBFF, 0xD800),
        )

        assertEquals(8, texts.map { it.toUnits().toList() }.toSet().size)
    }

    @Test
    fun `bytes that are not UTF-8 have no exact text and print one replacement per bad sequence on POSIX`() {
        val names = listOf(
            posix(0x63, 0x61, 0x66, 0xE9),
            posix(0x78, 0xED, 0xA0, 0x80, 0x79),
            posix(0x61, 0xC3),
            posix(0xE2, 0x82),
            posix(0xF0, 0x9F, 0x98, 0x80),
        )

        assertEquals(listOf(null, null, null, null, text(0xD83D, 0xDE00)), names.map { it.toStringOrNull() })
        assertEquals(
            listOf("caf$replacement", "x$replacement$replacement${replacement}y", "a$replacement", replacement,
                text(0xD83D, 0xDE00)),
            names.map { it.lossy(Flavour.Posix) },
        )
    }

    @Test
    fun `a lone surrogate prints one replacement on Windows`() {
        val names = listOf(
            windows(0x78, 0xED, 0xA0, 0x80, 0x79),
            windows(0xED, 0xB0, 0x80),
            windows(0xED, 0xAF, 0xBF, 0xED, 0xA0, 0x80),
            windows(0xF0, 0x90, 0x80, 0x80),
        )

        assertEquals(listOf(null, null, null, text(0xD800, 0xDC00)), names.map { it.toStringOrNull() })
        assertEquals(
            listOf("x${replacement}y", replacement, "$replacement$replacement", text(0xD800, 0xDC00)),
            names.map { it.lossy(Flavour.Windows) },
        )
    }

    @Test
    fun `Windows takes only well formed WTF-8 and POSIX takes any bytes`() {
        val refused = listOf(
            bytes(0xED, 0xA0, 0xBD, 0xED, 0xB8, 0x80),
            bytes(0xFF),
            bytes(0xC0, 0x80),
            bytes(0xED, 0xA0),
            bytes(0xF4, 0x90, 0x80, 0x80),
        )

        assertEquals(listOf(null, null, null, null, null), refused.map { osStringOrNull(it, Flavour.Windows) })
        assertEquals(
            refused.map { it.toList() },
            refused.map { osStringOrNull(it, Flavour.Posix)?.encodedBytes()?.toList() },
        )
        assertNotNull(osStringOrNull(bytes(0xED, 0xA0, 0x80), Flavour.Windows))
        assertNotNull(osStringOrNull(bytes(), Flavour.Windows))
    }

    @Test
    fun `two surrogate halves joined on Windows become one character`() {
        val lead = OsString(text(0xD83D))
        val trail = OsString(text(0xDE00))

        val joined = lead.concat(trail, Flavour.Windows)

        assertEquals(bytes(0xF0, 0x9F, 0x98, 0x80).toList(), joined.encodedBytes().toList())
        assertEquals(text(0xD83D, 0xDE00), joined.toStringOrNull())
        assertEquals(
            bytes(0xED, 0xA0, 0xBD, 0xED, 0xB8, 0x80).toList(),
            lead.concat(trail, Flavour.Posix).encodedBytes().toList(),
        )
        assertEquals(
            bytes(0xED, 0xA0, 0xBD, 0x78).toList(),
            lead.concat(OsString("x"), Flavour.Windows).encodedBytes().toList(),
        )
    }

    @Test
    fun `a name that is not text prints escaped so two such names print apart`() {
        assertEquals(
            listOf(
                "caf\\xE9",
                "caf\\xE8",
                "x\\xED\\xA0\\x80y",
                "\\xE2\\x82",
                "C:\\\\x",
                "a${text(0xD83D, 0xDE00)}\\xFF",
            ),
            listOf(
                posix(0x63, 0x61, 0x66, 0xE9),
                posix(0x63, 0x61, 0x66, 0xE8),
                posix(0x78, 0xED, 0xA0, 0x80, 0x79),
                posix(0xE2, 0x82),
                OsString("C:\\x"),
                posix(0x61, 0xF0, 0x9F, 0x98, 0x80, 0xFF),
            ).map { it.escaped(Flavour.Posix) },
        )
        assertEquals(
            listOf("x\\u{d800}y", "\\u{dbff}\\u{d800}", "C:\\\\x", text(0xD83D, 0xDE00)),
            listOf(
                windows(0x78, 0xED, 0xA0, 0x80, 0x79),
                windows(0xED, 0xAF, 0xBF, 0xED, 0xA0, 0x80),
                OsString("C:\\x"),
                windows(0xF0, 0x9F, 0x98, 0x80),
            ).map { it.escaped(Flavour.Windows) },
        )
    }

    @Test
    fun `what does not show is escaped as Rust escapes it`() {
        // Each expected escape is what rustc's own {:?} prints for the name.
        val printed = mapOf(
            "a${Char(0x1B)}[31mred" to "a\\u{1b}[31mred",
            "two\nlines\r\t" to "two\\nlines\\r\\t",
            "nul${Char(0)}" to "nul\\0",
            "del${Char(0x7F)}" to "del\\u{7f}",
            "c1${Char(0x9B)}" to "c1\\u{9b}",
            "9.41${Char(0x202F)}AM" to "9.41\\u{202f}AM",
            "rtl${Char(0x202E)}" to "rtl\\u{202e}",
            "line${Char(0x2028)}" to "line\\u{2028}",
            "own${Char(0xE000)}" to "own\\u{e000}",
            "none${Char(0xFFFF)}" to "none\\u{ffff}",
            // An invisible tag, a private character, the last code point there is, and a control of musical notation.
            "tag${text(0xDB40, 0xDC41)}" to "tag\\u{e0041}",
            "far${text(0xDB80, 0xDC00)}${text(0xDBFF, 0xDFFF)}" to "far\\u{f0000}\\u{10ffff}",
            "beam${text(0xD834, 0xDD73)}" to "beam\\u{1d173}",
            // Format controls of shorthand, hieroglyphs and Kaithi.
            "short${text(0xD82F, 0xDCA0)}" to "short\\u{1bca0}",
            "glyph${text(0xD80D, 0xDC30)}" to "glyph\\u{13430}",
            "kaithi${text(0xD804, 0xDCBD)}" to "kaithi\\u{110bd}",
            "a b ${Char(0xE9)} ${Char(0x65E5)} ${text(0xD83D, 0xDE00)}" to
                "a b ${Char(0xE9)} ${Char(0x65E5)} ${text(0xD83D, 0xDE00)}",
        )

        for (flavour in Flavour.entries) {
            assertEquals(printed.values.toList(), printed.keys.map { OsString(it).escaped(flavour) })
        }
    }

    @Test
    fun `units that are not WTF-8 print each byte escaped on Windows so two such names print apart`() {
        // Taken as given, as a record read from a stream is, so these never passed the WTF-8 check.
        val names = listOf(
            bytes(0x63, 0x61, 0x66, 0xE9),
            bytes(0x63, 0x61, 0x66, 0xE8),
            bytes(0xE2, 0x82, 0x5C),
            bytes(0x61, 0xED, 0xA0, 0x80, 0xED, 0xB0, 0x80),
        ).map { OsString.fromSystemBytes(it) }

        assertEquals(
            listOf("caf\\xE9", "caf\\xE8", "\\xE2\\x82\\\\", "a\\u{d800}\\u{dc00}"),
            names.map { it.escaped(Flavour.Windows) },
        )
    }

    @Test
    fun `a name that spells an escape prints apart from the bytes it spells`() {
        val text = OsString("caf\\xE9")
        val bytes = posix(0x63, 0x61, 0x66, 0xE9)
        val surrogateText = OsString("x\\u{d800}")
        val surrogate = windows(0x78, 0xED, 0xA0, 0x80)

        assertNotEquals(text.escaped(Flavour.Posix), bytes.escaped(Flavour.Posix))
        assertNotEquals(surrogateText.escaped(Flavour.Windows), surrogate.escaped(Flavour.Windows))
    }

    @Test
    fun `names order by unsigned units`() {
        val ordered = listOf(OsString(""), OsString("B"), OsString("a"), OsString("ab"), posix(0x7F), posix(0x80))

        assertEquals(ordered, ordered.reversed().sorted())
    }

    @Test
    fun `an OsString keeps its own copy of the bytes`() {
        val source = bytes(0x61)
        val name = OsString.fromEncodedBytesOrNull(source)!!

        source[0] = 0x62
        name.encodedBytes()[0] = 0x63

        assertEquals(OsString("a"), name)
        assertEquals(OsString("a").hashCode(), name.hashCode())
    }

    @Test
    fun `an empty name is empty and text appends to a name`() {
        assertTrue(OsString("").isEmpty())
        assertEquals(OsString("ab"), OsString("a") + "b")
        assertEquals(OsString("ab"), OsString("a") + OsString("b"))
    }

    @Test
    fun `units a system call gave are kept as they are`() =
        assertEquals(listOf(0xFF.toByte()), OsString.fromSystemBytes(bytes(0xFF)).encodedBytes().toList())

    @Test
    fun `a name that is text prints as that text`() {
        assertEquals("caf\u00E9", OsString("caf\u00E9").toString())
        assertNull(posix(0xFF).toStringOrNull())
    }
}
