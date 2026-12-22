package com.fromwau.kern.fs

import com.fromwau.kern.path.Flavour
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.fromSystemBytes
import com.fromwau.kern.path.hostFlavour
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NameProblemTest {
    @Test
    fun `an ordinary name has no problem`() {
        assertNull("app.toml".nameProblem())
        assertNull(".hidden".nameProblem())
        assertNull("...".nameProblem())
        assertNull(" a ".nameProblem())
    }

    @Test
    fun `a name holding a NUL is Nul`() {
        assertEquals(NameProblem.Nul, "a\u0000b".nameProblem())
    }

    @Test
    fun `an empty name is Empty`() {
        assertEquals(NameProblem.Empty, "".nameProblem())
    }

    @Test
    fun `a name of only whitespace is one name`() {
        assertNull(" \t".nameProblem())
    }

    @Test
    fun `a dot or two dots name a folder rather than an entry in it`() {
        assertEquals(NameProblem.Dot, ".".nameProblem())
        assertEquals(NameProblem.DotDot, "..".nameProblem())
    }

    @Test
    fun `a slash is a Separator on every platform`() {
        assertEquals(NameProblem.Separator, "a/b".nameProblem())
        assertEquals(NameProblem.Separator, "/".nameProblem())
    }

    @Test
    fun `a backslash is a Separator only on Windows`() {
        assertEquals(NameProblem.Separator.takeIf { hostFlavour == Flavour.Windows }, "a\\b".nameProblem())
    }

    @Test
    fun `the longest name kern accepts is 255 bytes`() {
        assertEquals(255, LONGEST_NAME_BYTES)
    }

    @Test
    fun `a name of 255 bytes in UTF-8 has no problem`() {
        assertNull("a".repeat(255).nameProblem())
    }

    @Test
    fun `a name of 256 bytes in UTF-8 is TooLong`() {
        assertEquals(NameProblem.TooLong, "a".repeat(256).nameProblem())
    }

    @Test
    fun `a name of 128 two-byte characters is TooLong though it holds only 128 characters`() {
        val name = "é".repeat(128)

        assertEquals(256, name.encodeToByteArray().size)
        assertEquals(NameProblem.TooLong, name.nameProblem())
        assertNull("é".repeat(127).nameProblem())
    }

    @Test
    fun `a staged name of 212 bytes has no problem`() {
        assertNull("a".repeat(212).nameProblem(staged = true))
        assertNull("é".repeat(106).nameProblem(staged = true))
    }

    @Test
    fun `a staged name of 213 or 255 bytes is TooLongToStage`() {
        assertEquals(NameProblem.TooLongToStage, "a".repeat(213).nameProblem(staged = true))
        assertEquals(NameProblem.TooLongToStage, "a".repeat(255).nameProblem(staged = true))
        assertEquals(NameProblem.TooLongToStage, "€".repeat(71).nameProblem(staged = true))
        assertEquals(NameProblem.TooLongToStage, "${"é".repeat(127)}a".nameProblem(staged = true))
    }

    @Test
    fun `a staged name of 256 bytes is TooLong`() {
        assertEquals(NameProblem.TooLong, "a".repeat(256).nameProblem(staged = true))
        assertEquals(NameProblem.TooLong, "é".repeat(128).nameProblem(staged = true))
    }

    @Test
    fun `a name of 213 bytes that is not staged has no problem`() {
        assertNull("a".repeat(213).nameProblem())
        assertNull("€".repeat(71).nameProblem())
    }

    @Test
    fun `a long name holding a separator is a Separator`() {
        assertEquals(NameProblem.Separator, "a/${"b".repeat(300)}".nameProblem())
    }

    @Test
    fun `a name holding a byte outside UTF-8 is NotWtf8 on Windows only`() {
        val name = OsString.fromSystemBytes(byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte()))

        assertEquals(NameProblem.NotWtf8, name.plainNameProblem(Flavour.Windows))
        assertNull(name.plainNameProblem(Flavour.Posix))
    }

    private fun problemOn(
        flavour: Flavour,
        name: String,
    ): NameProblem? = OsString(name).nameProblem(staged = false, flavour)

    @Test
    fun `a name that reads as a drive is DriveRelative on Windows only`() {
        for (name in listOf("c:y", "c:", "Z:notes.txt", "c:.")) {
            assertEquals(NameProblem.DriveRelative, problemOn(Flavour.Windows, name), name)
            assertNull(problemOn(Flavour.Posix, name), name)
        }
        for (name in listOf("ab:c", "1:x", ":x", "c", ".c:y")) assertNull(problemOn(Flavour.Windows, name), name)
    }

    @Test
    fun `text and units that read as a drive are judged alike`() {
        val expected = NameProblem.DriveRelative.takeIf { hostFlavour == Flavour.Windows }

        assertEquals(listOf(expected, expected), listOf("c:y".nameProblem(), OsString("c:y").nameProblem()))
    }

    @Test
    fun `an earlier problem of a name that reads as a drive wins`() {
        assertEquals(NameProblem.Separator, problemOn(Flavour.Windows, "c:/y"))
        assertEquals(NameProblem.TooLong, problemOn(Flavour.Windows, "c:${"y".repeat(254)}"))
    }

    @Test
    fun `a name that reads as a drive is still taken where an entry is only looked at or removed`() {
        assertNull(OsString("c:y").plainNameProblem(Flavour.Windows))
    }

    @Test
    fun `a name holding a lone surrogate is one name on Windows`() {
        assertNull(OsString("a${Char(0xD800)}").plainNameProblem(Flavour.Windows))
    }
}
