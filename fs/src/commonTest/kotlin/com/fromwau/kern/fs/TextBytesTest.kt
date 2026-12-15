package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

// The same text gives the same bytes, the same text back and the same name verdict on every platform.
class TextBytesTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanup() = dir.deleteTree()

    @Test
    fun `a lone surrogate in the text of a file is written as the bytes of the replacement character`() {
        val file = dir / "text"
        file.writeText("a${Char(0xD800)}").assertSuccess()

        val expected = byteArrayOf(0x61, 0xEF.toByte(), 0xBF.toByte(), 0xBD.toByte())
        assertContentEquals(expected, file.readBytes().assertSuccess())
    }

    @Test
    fun `an encoded surrogate reads as one replacement character per byte`() {
        val file = dir / "bytes"
        file.writeBytes(byteArrayOf(0x61, 0xED.toByte(), 0xA0.toByte(), 0x80.toByte())).assertSuccess()

        assertEquals("a���", file.readText().assertSuccess())
    }

    @Test
    fun `a name typed as a String holding half of a surrogate pair is no name on any platform`() {
        val high = Char(0xD800)

        assertEquals(
            listOf(NameProblem.UnpairedSurrogate, NameProblem.UnpairedSurrogate, null),
            listOf("x$high", "a".repeat(253) + high, "x$high${Char(0xDC00)}").map { it.nameProblem() },
        )
    }

    @Test
    fun `a name typed with half of a surrogate pair is refused by a writer before the system sees it`() {
        val half = "x${Char(0xD800)}"
        val problem = RelativePathProblem.BadName(0, OsString(half), NameProblem.UnpairedSurrogate)

        dir.writer().assertSuccess().use { writer ->
            val refused = FileError.InvalidRelativePath(writer.root, OsString("$half/notes"), problem)
            assertEquals(Err(refused), writer.writeText("$half/notes", "a"))
        }

        assertEquals(emptyList(), fileCalls.list(dir))
    }
}
