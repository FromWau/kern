package com.fromwau.kern.text

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class ChunkedRecordsTest {
    private sealed interface PieceError : ResultError {
        data class TooLong(val limitBytes: Long, val atLeastBytes: Long) : PieceError

        data object Failed : PieceError
    }

    /** An input handing out [pieces] one read each, then its end, counting the reads in [reads]. */
    private class Pieces(vararg pieces: ByteArray) {
        private val remaining = ArrayDeque(pieces.toList())
        var reads = 0

        fun read(buffer: ByteArray): Result<Int, PieceError> {
            reads++
            val piece = remaining.removeFirstOrNull() ?: return Ok(0)
            piece.copyInto(buffer)
            return Ok(piece.size)
        }
    }

    private fun chunked(
        readChunk: (ByteArray) -> Result<Int, PieceError>,
        held: LinesAndRecords = LinesAndRecords(),
    ) = ChunkedLinesAndRecords(
        chunkBytes = 64,
        readChunk = readChunk,
        tooLong = { limit, atLeast -> PieceError.TooLong(limit, atLeast) },
        held = held,
    )

    private fun String.nul(): ByteArray = replace('0', '\u0000').encodeToByteArray()

    /** Each record as text, or the error that ended them. */
    private fun ChunkedLinesAndRecords<PieceError>.recordsAsText(
        separator: Byte = 0,
        maxRecordBytes: Int? = null,
        keepSeparator: Boolean = false,
    ): List<Any> = records(separator, maxRecordBytes, keepSeparator)
        .map { record ->
            when (record) {
                is Result.Success -> record.value.decodeToString()
                is Result.Error -> record.error
            }
        }
        .toList()

    @Test
    fun `the separator is left out and a last record needs none`() {
        assertEquals(listOf("a", "b", "c"), chunked(Pieces("a0b0c".nul())::read).recordsAsText())
        assertEquals(listOf("a", "b"), chunked(Pieces("a0b0".nul())::read).recordsAsText())
    }

    @Test
    fun `an empty input has no record`() {
        assertEquals(emptyList(), chunked(Pieces()::read).recordsAsText())
    }

    @Test
    fun `two separators in a row hold an empty record and a lone separator is one`() {
        assertEquals(listOf("a", "", "b"), chunked(Pieces("a00b".nul())::read).recordsAsText())
        assertEquals(listOf(""), chunked(Pieces("0".nul())::read).recordsAsText())
        assertEquals(listOf("", ""), chunked(Pieces("00".nul())::read).recordsAsText())
    }

    @Test
    fun `records join pieces and keep LF and CR as bytes of the record`() {
        val input = chunked(Pieces("li".nul(), "ne\r\none0tw".nul(), "o\r0".nul())::read)

        assertEquals(listOf("line\r\none", "two\r"), input.recordsAsText())
    }

    @Test
    fun `any byte can separate records`() {
        val input = chunked(Pieces("a,b c".encodeToByteArray())::read)

        assertEquals(listOf("a", "b c"), input.recordsAsText(separator = ','.code.toByte()))
    }

    @Test
    fun `a record holds its bytes exactly however they are split into pieces`() {
        val bytes = byteArrayOf(0x61, 0xFF.toByte(), 0x0D, 0, 0xC3.toByte(), 0, 0x0A)
        // An empty piece would read as the end, so each piece holds a byte.
        for (cut in 1 until bytes.size) {
            val pieces = Pieces(bytes.copyOfRange(0, cut), bytes.copyOfRange(cut, bytes.size))

            val records = chunked(pieces::read).records(0, null).map { (it as Result.Success).value }.toList()

            assertEquals(3, records.size, "cut at $cut")
            assertContentEquals(byteArrayOf(0x61, 0xFF.toByte(), 0x0D), records[0], "cut at $cut")
            assertContentEquals(byteArrayOf(0xC3.toByte()), records[1], "cut at $cut")
            assertContentEquals(byteArrayOf(0x0A), records[2], "cut at $cut")
        }
    }

    @Test
    fun `a record past maxRecordBytes is the tooLong error and the last item`() {
        val input = chunked(Pieces("ok0too long0after0".nul())::read)

        assertEquals(
            listOf("ok", PieceError.TooLong(limitBytes = 5, atLeastBytes = 8)),
            input.recordsAsText(maxRecordBytes = 5),
        )
    }

    @Test
    fun `a record of exactly maxRecordBytes comes also when its separator arrives in the next read`() {
        val input = chunked(Pieces("abcde".nul(), "0f".nul())::read)

        assertEquals(listOf("abcde", "f"), input.recordsAsText(maxRecordBytes = 5))
    }

    @Test
    fun `a CR before the separator counts toward maxRecordBytes`() {
        val input = chunked(Pieces("abc\r0".nul())::read)

        assertEquals(
            listOf(PieceError.TooLong(limitBytes = 3, atLeastBytes = 4)),
            input.recordsAsText(maxRecordBytes = 3),
        )
    }

    @Test
    fun `a record longer than can be held is the tooLong error naming the most held`() {
        val input = chunked(Pieces("abc".nul(), "def".nul())::read, held = LinesAndRecords(mostBytes = 4))

        assertEquals(listOf(PieceError.TooLong(limitBytes = 4, atLeastBytes = 6)), input.recordsAsText())
    }

    @Test
    fun `a failed read is the last item after the records before it`() {
        val pieces = Pieces("one0part".nul())
        val input = chunked({ buffer -> if (pieces.reads == 0) pieces.read(buffer) else Err(PieceError.Failed) })

        assertEquals(listOf("one", PieceError.Failed), input.recordsAsText())
    }

    @Test
    fun `lines records and reads draw on one buffer`() {
        val input = chunked(Pieces("head\nname0other0rest".nul())::read)
        val into = ByteArray(5)

        assertEquals(Ok("head"), input.lines(maxLineBytes = null).first())
        assertContentEquals("name".nul(), (input.records(0, null).first() as Result.Success).value)
        assertEquals(Ok(5), input.read(into))
        assertContentEquals("other".nul(), into.copyOf(5))
        assertEquals(listOf("", "rest"), input.recordsAsText())
    }

    @Test
    fun `lines after records that searched every held byte for a separator still find their LF`() {
        val input = chunked(Pieces("abc\nd".encodeToByteArray())::read)

        assertEquals(
            listOf(PieceError.TooLong(limitBytes = 2, atLeastBytes = 5)),
            input.recordsAsText(maxRecordBytes = 2),
        )
        assertEquals(listOf(Ok("abc"), Ok("d")), input.lines(maxLineBytes = null).toList())
    }

    @Test
    fun `each step of the records runs inside around and it can end them`() {
        val input = chunked(Pieces("a0b0".nul())::read)
        var steps = 0

        val records = input.records(0, null) { next ->
            steps++
            next()
        }

        assertEquals(listOf("a", "b"), records.map { (it as Result.Success).value.decodeToString() }.toList())
        assertEquals(3, steps)
        assertEquals(listOf(Err(PieceError.Failed)), input.records(0, null) { Err(PieceError.Failed) }.toList())
    }

    @Test
    fun `a kept separator ends each record and a last record without one comes without one`() {
        assertEquals(listOf("a\u0000", "b"), chunked(Pieces("a0b".nul())::read).recordsAsText(keepSeparator = true))
        assertEquals(
            listOf("a\u0000", "b\u0000"),
            chunked(Pieces("a0b0".nul())::read).recordsAsText(keepSeparator = true),
        )
    }

    @Test
    fun `with the separator kept an empty input has no record and lone separators are records of their own`() {
        assertEquals(emptyList(), chunked(Pieces()::read).recordsAsText(keepSeparator = true))
        assertEquals(
            listOf("\u0000", "\u0000"),
            chunked(Pieces("00".nul())::read).recordsAsText(keepSeparator = true),
        )
    }

    @Test
    fun `records with their separator joined give back the input however it is split into pieces`() {
        val inputs = listOf(
            byteArrayOf(0x61, 0xFF.toByte(), 0x0D, 0, 0xC3.toByte(), 0, 0, 0x0A),
            byteArrayOf(0x61, 0xFF.toByte(), 0x0D, 0, 0xC3.toByte(), 0, 0, 0x0A, 0),
        )
        for (bytes in inputs) {
            // An empty piece would read as the end, so each piece holds a byte.
            for (cut in 1 until bytes.size) {
                val pieces = Pieces(bytes.copyOfRange(0, cut), bytes.copyOfRange(cut, bytes.size))

                val records = chunked(pieces::read)
                    .records(0, null, keepSeparator = true)
                    .map { (it as Result.Success).value }
                    .toList()

                assertEquals(4, records.size, "cut at $cut of ${bytes.size}")
                assertContentEquals(byteArrayOf(0x61, 0xFF.toByte(), 0x0D, 0), records[0], "cut at $cut")
                assertContentEquals(byteArrayOf(0xC3.toByte(), 0), records[1], "cut at $cut")
                assertContentEquals(byteArrayOf(0), records[2], "cut at $cut")
                assertContentEquals(bytes, records.reduce { joined, record -> joined + record }, "cut at $cut")
            }
        }
    }

    @Test
    fun `a kept separator does not count toward maxRecordBytes`() {
        val input = chunked(Pieces("abcde".nul(), "0f0toolong".nul())::read)

        assertEquals(
            listOf("abcde\u0000", "f\u0000", PieceError.TooLong(limitBytes = 5, atLeastBytes = 7)),
            input.recordsAsText(maxRecordBytes = 5, keepSeparator = true),
        )
    }

    @Test
    fun `records with and without their separator draw on one buffer`() {
        val input = chunked(Pieces("a0b0c".nul())::read)

        assertContentEquals("a".nul(), (input.records(0, null).first() as Result.Success).value)
        assertEquals(listOf("b\u0000", "c"), input.recordsAsText(keepSeparator = true))
    }
}
