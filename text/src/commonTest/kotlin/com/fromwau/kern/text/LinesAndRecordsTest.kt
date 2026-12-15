package com.fromwau.kern.text

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LinesAndRecordsTest {
    @Test
    fun `a line ends at LF or CRLF and a lone CR stays in it`() = assertEquals(
        listOf("lf", "crlf", "lone\rcr", "last"),
        linesOf("lf\ncrlf\r\nlone\rcr\nlast".encodeToByteArray()),
    )

    @Test
    fun `the same lines come however the bytes are split into pieces`() {
        val bytes = "café\r\n\r\nend\r".encodeToByteArray()
        for (cut in 0..bytes.size) {
            val pieces = listOf(bytes.copyOfRange(0, cut), bytes.copyOfRange(cut, bytes.size))
            assertEquals(listOf("café", "", "end\r"), linesOf(*pieces.toTypedArray()), "cut at $cut")
        }
    }

    @Test
    fun `bytes that are no UTF-8 become replacement characters and the line still comes`() = assertEquals(
        listOf("ok", "��bad", "after"),
        linesOf(byteArrayOf(0x6F, 0x6B, 0x0A, 0xFF.toByte(), 0xFE.toByte(), 0x62, 0x61, 0x64, 0x0A) + "after\n".bytes()),
    )

    @Test
    fun `a NUL byte stays in its line`() = assertEquals(listOf("a\u0000b", "c"), linesOf("a\u0000b\nc\n".bytes()))

    @Test
    fun `a line past the limit is TooLong whether its end has come or not and nothing is taken`() {
        val lines = LinesAndRecords()
        check(lines.add("abcd".bytes(), 4))
        assertEquals(Split.TooLong(3, 4), lines.nextLine(maxLineBytes = 3))
        check(lines.add("\nx\n".bytes(), 3))
        assertEquals(Split.TooLong(3, 4), lines.nextLine(maxLineBytes = 3))
        assertEquals(Split.Piece("abcd"), lines.nextLine(maxLineBytes = 4))
    }

    @Test
    fun `a CR waiting for its LF does not count toward the limit`() {
        val lines = LinesAndRecords()
        check(lines.add("abc\r".bytes(), 4))
        assertEquals(Split.Incomplete, lines.nextLine(maxLineBytes = 3))
        check(lines.add("\n".bytes(), 1))
        assertEquals(Split.Piece("abc"), lines.nextLine(maxLineBytes = 3))
    }

    @Test
    fun `a negative limit leaves no line short enough`() {
        val lines = LinesAndRecords()
        check(lines.add("\n".bytes(), 1))
        assertEquals(Split.TooLong(-1, 0), lines.nextLine(maxLineBytes = -1))
    }

    @Test
    fun `the last line without LF comes at the finish and nothing after`() {
        val lines = LinesAndRecords()
        check(lines.add("one\ntwo".bytes(), 7))
        assertEquals(Split.Piece("one"), lines.nextLine())
        assertEquals(Split.Incomplete, lines.nextLine())
        assertEquals(Split.Piece("two"), lines.finishLine())
        assertNull(lines.finishLine())
    }

    @Test
    fun `take hands out the held bytes as they arrived after the lines already taken`() {
        val lines = LinesAndRecords()
        check(lines.add("one\r\ntwo\r\nthr".bytes(), 13))
        assertEquals(Split.Piece("one"), lines.nextLine())
        val buffer = ByteArray(4)
        assertEquals("two\r", buffer.decodeToString(0, lines.take(buffer)))
        assertEquals("\nthr", buffer.decodeToString(0, lines.take(buffer)))
        assertEquals(0, lines.take(buffer))
    }

    @Test
    fun `a long line arriving in many pieces is whole`() {
        val lines = LinesAndRecords()
        val piece = "x".repeat(1000).bytes()
        repeat(100) {
            check(lines.add(piece, piece.size))
            assertEquals(Split.Incomplete, lines.nextLine())
        }
        check(lines.add("\n".bytes(), 1))
        assertEquals(Split.Piece("x".repeat(100_000)), lines.nextLine())
    }

    @Test
    fun `bytes past the most one array holds are refused and those held stay`() {
        val lines = LinesAndRecords(mostBytes = 8)

        assertEquals(true, lines.add("abcdef".bytes(), 6))
        assertEquals(false, lines.add("ghi".bytes(), 3))
        assertEquals(6, lines.heldBytes)
        assertEquals(Split.Piece("abcdef"), lines.finishLine())
    }

    private fun String.bytes() = encodeToByteArray()

    /** Every line [pieces] hold, added one piece at a time, then the last at the finish. */
    private fun linesOf(vararg pieces: ByteArray): List<String> {
        val lines = LinesAndRecords()
        val found = mutableListOf<String>()
        for (piece in pieces) {
            check(lines.add(piece, piece.size))
            while (true) found += (lines.nextLine() as? Split.Piece ?: break).value
        }
        (lines.finishLine() as? Split.Piece)?.let { found += it.value }
        return found
    }
}
