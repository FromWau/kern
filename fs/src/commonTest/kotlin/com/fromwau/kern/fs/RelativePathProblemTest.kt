package com.fromwau.kern.fs

import com.fromwau.kern.path.Flavour
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.hostFlavour
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RelativePathProblemTest {
    @Test
    fun `a path of plain names has no problem`() {
        assertNull("a".relativePathProblem())
        assertNull("bin/tool".relativePathProblem())
        assertNull("a.b/.hidden/c d".relativePathProblem())
    }

    @Test
    fun `a leading slash is Absolute`() {
        assertEquals(RelativePathProblem.Absolute, "/etc/passwd".relativePathProblem())
    }

    @Test
    fun `a leading backslash is Absolute on Windows and starts a name elsewhere`() {
        val expected = if (hostFlavour == Flavour.Windows) RelativePathProblem.Absolute else null
        assertEquals(expected, "\\Windows".relativePathProblem())
    }

    @Test
    fun `a drive at the start is Absolute on Windows and part of a name elsewhere`() {
        val expected = if (hostFlavour == Flavour.Windows) RelativePathProblem.Absolute else null
        assertEquals(expected, "C:\\x".relativePathProblem())
        assertEquals(expected, "c:x".relativePathProblem())
        assertEquals(expected, "Z:".relativePathProblem())
    }

    @Test
    fun `a drive after the start is BadName DriveRelative at its index on Windows and part of a name elsewhere`() {
        val bad = RelativePathProblem.BadName(1, OsString("c:y"), NameProblem.DriveRelative)
        val judged = OsString("sub/c:y").relativePathProblem { _, name -> name.nameProblem(false, Flavour.Windows) }

        assertEquals(bad, judged)
        val here = bad.takeIf { hostFlavour == Flavour.Windows }
        assertEquals(here, "sub/c:y".relativePathProblem())
        assertEquals(here, OsString("sub/c:y").relativePathProblem())
        assertNull("sub/ab:c".relativePathProblem())
    }

    @Test
    fun `a colon after more than one character is no drive`() {
        assertNull("ab:c".relativePathProblem())
        assertNull("1:x".relativePathProblem())
    }

    @Test
    fun `a dot dot name is BadName DotDot at its index`() {
        assertEquals(RelativePathProblem.BadName(1, OsString(".."), NameProblem.DotDot), "a/../b".relativePathProblem())
    }

    @Test
    fun `a dot name is BadName Dot`() {
        assertEquals(RelativePathProblem.BadName(0, OsString("."), NameProblem.Dot), "./a".relativePathProblem())
    }

    @Test
    fun `two slashes in a row are an Empty name between them`() {
        assertEquals(RelativePathProblem.BadName(1, OsString(""), NameProblem.Empty), "a//b".relativePathProblem())
    }

    @Test
    fun `a trailing slash is an Empty name after it`() {
        assertEquals(RelativePathProblem.BadName(1, OsString(""), NameProblem.Empty), "bin/".relativePathProblem())
    }

    @Test
    fun `a backslash inside a name is Separator only on Windows`() {
        val expected = RelativePathProblem.BadName(1, OsString("b\\c"), NameProblem.Separator)
            .takeIf { hostFlavour == Flavour.Windows }

        assertEquals(expected, "a/b\\c".relativePathProblem())
    }

    @Test
    fun `a NUL in a name is Nul`() {
        assertEquals(
            RelativePathProblem.BadName(0, OsString("a${Char(0)}"), NameProblem.Nul),
            "a${Char(0)}/b".relativePathProblem(),
        )
    }

    @Test
    fun `the empty string is one Empty name`() {
        assertEquals(RelativePathProblem.BadName(0, OsString(""), NameProblem.Empty), "".relativePathProblem())
    }

    @Test
    fun `the first bad name is the one named`() {
        assertEquals(
            RelativePathProblem.BadName(0, OsString(".."), NameProblem.DotDot),
            "../a/..".relativePathProblem(),
        )
    }

    @Test
    fun `a name longer than 255 bytes is TooLong`() {
        val long = "z".repeat(256)

        assertEquals(
            RelativePathProblem.BadName(1, OsString(long), NameProblem.TooLong),
            "docs/$long/a.txt".relativePathProblem(),
        )
        assertNull("docs/${"z".repeat(255)}/a.txt".relativePathProblem())
    }

    @Test
    fun `a staged path judges its last name by the stage length`() {
        val over = "é".repeat(106) + "a"

        assertEquals(213, over.encodeToByteArray().size)
        assertEquals(
            RelativePathProblem.BadName(1, OsString(over), NameProblem.TooLongToStage),
            "packages/$over".relativePathProblem(staged = true),
        )
        assertNull("packages/${"é".repeat(106)}".relativePathProblem(staged = true))
        assertNull("packages/$over".relativePathProblem())
    }

    @Test
    fun `a staged path takes a folder name on the way of 255 bytes`() {
        assertNull("${"z".repeat(255)}/1.0".relativePathProblem(staged = true))
    }

    @Test
    fun `a staged path of a name over 255 bytes is TooLong`() {
        val long = "z".repeat(256)

        assertEquals(
            RelativePathProblem.BadName(0, OsString(long), NameProblem.TooLong),
            "$long/1.0".relativePathProblem(staged = true),
        )
        assertEquals(
            RelativePathProblem.BadName(1, OsString(long), NameProblem.TooLong),
            "packages/$long".relativePathProblem(staged = true),
        )
    }

    @Test
    fun `BadName holds the name as units`() {
        assertEquals(RelativePathProblem.BadName(1, OsString(".."), NameProblem.DotDot), "a/../b".relativePathProblem())
        val long = OsString.fromEncodedBytesOrNull(ByteArray(256) { 0xE9.toByte() })
            ?: return println("names not in UTF-8 are not names on this host")
        val path = OsString("a/") + long

        assertEquals(RelativePathProblem.BadName(1, long, NameProblem.TooLong), path.relativePathProblem())
    }

    @Test
    fun `a path of units is split and judged as text is`() {
        assertEquals(RelativePathProblem.Absolute, OsString("/etc").relativePathProblem())
        assertEquals(
            RelativePathProblem.BadName(1, OsString(""), NameProblem.Empty),
            OsString("bin/").relativePathProblem(),
        )
        assertNull(OsString("a${Char(0xD800)}/b").relativePathProblem())
    }
}
