package com.fromwau.kern.text

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class ChunkedLinesTest {
    private sealed interface PieceError : ResultError {
        data class TooLong(val limitBytes: Long, val atLeastBytes: Long) : PieceError

        data object Failed : PieceError
    }

    /** An input handing out [pieces] one read each, then its end, counting the reads in [reads]. */
    private class Pieces(vararg pieces: String) {
        private val remaining = ArrayDeque(pieces.map { it.encodeToByteArray() })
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

    @Test
    fun `a read after lines gets the bytes the lines read past`() {
        val input = chunked(Pieces("one\r\ntw", "o\nrest")::read)
        val into = ByteArray(16)

        assertEquals(Ok("one"), input.lines(maxLineBytes = null).first())
        assertEquals(Ok(2), input.read(into))
        assertContentEquals("tw".encodeToByteArray(), into.copyOf(2))
        assertEquals(listOf(Ok("o"), Ok("rest")), input.lines(maxLineBytes = null).toList())
    }

    @Test
    fun `a read hands out what is held before it reads again`() {
        val pieces = Pieces("a\nbcdef")
        val input = chunked(pieces::read)
        val into = ByteArray(3)

        assertEquals(Ok("a"), input.lines(maxLineBytes = null).first())
        assertEquals(Ok(3), input.read(into))
        assertContentEquals("bcd".encodeToByteArray(), into)
        assertEquals(Ok(2), input.read(into))
        assertEquals(1, pieces.reads)
        assertEquals(Ok(0), input.read(into))
    }

    @Test
    fun `lines leave out LF and CRLF and the last line needs neither`() {
        val input = chunked(Pieces("a\r", "\nb\n", "c")::read)

        assertEquals(listOf(Ok("a"), Ok("b"), Ok("c")), input.lines(maxLineBytes = null).toList())
    }

    @Test
    fun `a line past maxLineBytes is the tooLong error and the last item`() {
        val input = chunked(Pieces("ok\ntoo long\nafter\n")::read)

        assertEquals(
            listOf(Ok("ok"), Err(PieceError.TooLong(limitBytes = 5, atLeastBytes = 8))),
            input.lines(maxLineBytes = 5).toList(),
        )
    }

    @Test
    fun `a line longer than can be held is the tooLong error naming the most held`() {
        val input = chunked(Pieces("abc", "def")::read, held = LinesAndRecords(mostBytes = 4))

        assertEquals(
            listOf(Err(PieceError.TooLong(limitBytes = 4, atLeastBytes = 6))),
            input.lines(maxLineBytes = null).toList(),
        )
    }

    @Test
    fun `a line that fits ending in a chunk the rest of which does not still comes and the rest is kept`() {
        val input = chunked(Pieces("abc", "\nxy")::read, held = LinesAndRecords(mostBytes = 4))

        assertEquals(listOf(Ok("abc"), Ok("xy")), input.lines(maxLineBytes = null).toList())
    }

    @Test
    fun `a read after a line too long to hold gets every byte not handed out`() {
        val input = chunked(Pieces("abc", "def")::read, held = LinesAndRecords(mostBytes = 4))
        val _ = input.lines(maxLineBytes = null).toList()
        val into = ByteArray(16)
        val read = mutableListOf<Byte>()

        while (true) {
            val count = (input.read(into) as Result.Success).value
            if (count == 0) break
            read += into.copyOf(count).toList()
        }

        assertEquals("abcdef", read.toByteArray().decodeToString())
    }

    @Test
    fun `a failed read is the last item after the lines before it`() {
        val pieces = Pieces("one\npart")
        val input = chunked({ buffer -> if (pieces.reads == 0) pieces.read(buffer) else Err(PieceError.Failed) })

        assertEquals(listOf(Ok("one"), Err(PieceError.Failed)), input.lines(maxLineBytes = null).toList())
    }

    @Test
    fun `each step of the lines runs inside around`() {
        val input = chunked(Pieces("a\nb\n")::read)
        var steps = 0

        val lines = input.lines(maxLineBytes = null) { next ->
            steps++
            next()
        }

        assertEquals(listOf(Ok("a"), Ok("b")), lines.toList())
        assertEquals(3, steps)
    }

    @Test
    fun `around can answer a step itself and that ends the lines when it is an error`() {
        val input = chunked(Pieces("a\nb\n")::read)

        val lines = input.lines(maxLineBytes = null) { Err(PieceError.Failed) }

        assertEquals(listOf(Err(PieceError.Failed)), lines.toList())
    }
}
