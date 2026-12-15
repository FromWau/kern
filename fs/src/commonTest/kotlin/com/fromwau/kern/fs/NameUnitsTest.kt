package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.result.assertSuccess
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NameUnitsTest {
    @Test
    fun `a leftover name is found on units`() {
        assertFalse(OsString(".a.txt.0123abcd.tmp").isLeftoverName())
        assertTrue(OsString(".a.txt.$A_WRITE_ID.tmp").isLeftoverName())
    }

    @Test
    fun `a leftover of a file whose name is not UTF-8 is found on units`() {
        val name = unitsOrNull(0x2E, 0x63, 0x61, 0x66, 0xE9) ?: return println(NOT_UNITS_HERE)

        assertTrue((name + ".$A_WRITE_ID.bak").isLeftoverName())
    }

    @Test
    fun `a name not in UTF-8 prints escaped`() {
        val name = unitsOrNull(0x63, 0x61, 0x66, 0xE9) ?: return println(NOT_UNITS_HERE)

        assertContains(FileError.NotFound(Path("/tmp") / name).toString(), "/tmp/caf\\xE9")
    }

    @Test
    fun `two names apart by one bad byte print apart`() {
        val first = unitsOrNull(0x63, 0x61, 0x66, 0xE9) ?: return println(NOT_UNITS_HERE)
        val second = unitsOrNull(0x63, 0x61, 0x66, 0xE8) ?: return println(NOT_UNITS_HERE)

        val printed = listOf(first, second).map { FileError.NotFound(Path("/tmp") / it).toString() }

        assertNotEquals(printed[0], printed[1])
    }

    @Test
    fun `a name of 255 bytes not in UTF-8 is not too long`() {
        val name = unitsOrNull(*IntArray(LONGEST_NAME_BYTES) { 0xE9 }) ?: return println(NOT_UNITS_HERE)

        assertNull((Path("/tmp") / name).pathError())
    }

    @Test
    fun `a name of 256 bytes not in UTF-8 is too long by its bytes`() {
        val name = unitsOrNull(*IntArray(LONGEST_NAME_BYTES + 1) { 0xE9 }) ?: return println(NOT_UNITS_HERE)
        val path = Path("/tmp") / name

        assertEquals(FileError.NameTooLong(path, LongName.Path, LONGEST_NAME_BYTES + 1), path.pathError())
    }

    @Test
    fun `units read from the system that spell half of a surrogate pair are no refused name`() {
        val name = unitsOrNull(0x78, 0xED, 0xA0, 0x80) ?: return println(NOT_UNITS_HERE)

        assertNull((Path("/tmp") / name).pathError())
        assertNull(name.nameProblem())
    }

    @Test
    fun `a name typed with half of a surrogate pair is UnpairedSurrogate`() {
        val typed = "x${Char(0xD800)}"

        assertEquals(NameProblem.UnpairedSurrogate, typed.nameProblem())
        assertEquals(
            RelativePathProblem.BadName(1, OsString(typed), NameProblem.UnpairedSurrogate),
            "a/$typed".relativePathProblem(),
        )
    }

    @Test
    fun `names between slashes split on units and join back`() {
        val names = OsString("a//b/").namesBetweenSlashes()

        assertEquals(listOf(OsString("a"), OsString(""), OsString("b"), OsString("")), names)
        assertEquals(OsString("a//b/"), names.joinedBySlashes())
    }

    @Test
    fun `a relative link target not in UTF-8 keeps its units joined to the folder of the link`() {
        val name = unitsOrNull(0x63, 0x61, 0x66, 0xE9) ?: return println(NOT_UNITS_HERE)

        val joined = linkedPath(Path("/srv/link"), Path(name))

        assertContentEquals((Path("/srv") / name).encodedBytes(), joined.encodedBytes())
    }

    @Test
    fun `a relative path not in UTF-8 keeps its units taken from the working directory`() {
        if (!workingDirectoryHere) return println(NO_WORKING_DIRECTORY)
        val name = unitsOrNull(0x63, 0x61, 0x66, 0xE9) ?: return println(NOT_UNITS_HERE)
        val here = Path(".").canonicalPath().assertSuccess()

        val canonical = Path(name).canonicalPath().assertSuccess()

        assertContentEquals((here / name).encodedBytes(), canonical.encodedBytes())
    }

    @Test
    fun `a leftover prints its paths escaped`() {
        val name = unitsOrNull(0x63, 0x61, 0x66, 0xE9) ?: return println(NOT_UNITS_HERE)

        val printed = Leftover.Backup(Path("/srv") / name, Path("/srv") / name, startedAt = null).toString()

        assertEquals("Backup(file=/srv/caf\\xE9, copy=/srv/caf\\xE9, startedAt=null, via=null)", printed)
    }

    @Test
    fun `a writer and its reader print their root escaped`() {
        val name = unitsOrNull(0x63, 0x61, 0x66, 0xE9) ?: return println(NOT_UNITS_HERE)
        val root = Path("/srv") / name
        val writer = Writer(root, root, rootRule = null, rootKey = null, boundaryKey = null, pins = emptyList())

        assertEquals("Writer(root=/srv/caf\\xE9, isPrivate=false)", writer.toString())
        assertEquals("Reader(root=/srv/caf\\xE9, isPrivate=false)", writer.reader.toString())
    }

    /** The name these bytes spell, or null on a host whose names cannot hold them, as a Windows host's cannot. */
    private fun unitsOrNull(vararg bytes: Int): OsString? =
        OsString.fromEncodedBytesOrNull(ByteArray(bytes.size) { bytes[it].toByte() })

    private companion object {
        const val NOT_UNITS_HERE = "names not in UTF-8 are not names on this host"
    }
}
