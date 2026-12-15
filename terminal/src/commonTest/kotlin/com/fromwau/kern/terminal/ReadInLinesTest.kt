package com.fromwau.kern.terminal

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class ReadInLinesTest {
    /** Standard input handing out [pieces] one read each, then its end, counting the reads in [reads]. */
    private class Pieces(vararg pieces: String) {
        private val remaining = ArrayDeque(pieces.map { it.encodeToByteArray() })
        var reads = 0

        fun read(buffer: ByteArray): Result<Int, ReadError> {
            reads++
            val piece = remaining.removeFirstOrNull() ?: return Ok(0)
            piece.copyInto(buffer)
            return Ok(piece.size)
        }
    }

    @Test
    fun `the first line of an input that never ends comes after one read`() {
        var reads = 0
        val endless = StandardInput { buffer ->
            reads++
            for (index in buffer.indices) buffer[index] = if (index % 2 == 0) 'y'.code.toByte() else '\n'.code.toByte()
            Ok(buffer.size)
        }

        assertEquals(Ok("y"), endless.lines(maxLineBytes = null).first())
        assertEquals(1, reads)
    }

    @Test
    fun `lines join pieces and a later readIn gets what the lines did not take`() {
        val input = StandardInput(Pieces("on", "e\r\ntw", "o\nthree\n")::read)

        assertEquals(listOf(Ok("one"), Ok("two")), input.lines(maxLineBytes = null).take(2).toList())
        assertContentEquals("three\n".encodeToByteArray(), input.readAll(maxBytes = null).assertSuccess())
    }

    @Test
    fun `a second sequence goes on where the first stopped`() {
        val input = StandardInput(Pieces("a\nb\nc")::read)

        assertEquals(Ok("a"), input.lines(maxLineBytes = null).first())
        assertEquals(listOf(Ok("b"), Ok("c")), input.lines(maxLineBytes = null).toList())
    }

    @Test
    fun `a failed read is the last item after the lines before it`() {
        val pieces = Pieces("one\npart")
        val failure = ReadError.Refused(SystemCause.InputOutput, 5)
        val input = StandardInput { buffer -> if (pieces.reads == 0) pieces.read(buffer) else Err(failure) }

        assertEquals(listOf(Ok("one"), Err(failure)), input.lines(maxLineBytes = null).toList())
    }

    @Test
    fun `a line past maxLineBytes is TooLarge and the last item`() {
        val input = StandardInput(Pieces("ok\ntoo long\nafter\n")::read)

        assertEquals(
            listOf(Ok("ok"), Err(ReadError.TooLarge(limitBytes = 5, atLeastBytes = 8))),
            input.lines(maxLineBytes = 5).toList(),
        )
    }

    @Test
    fun `an empty input has no lines and the last line needs no newline`() {
        assertEquals(emptyList(), StandardInput(Pieces()::read).lines(maxLineBytes = null).toList())
        assertEquals(listOf(Ok("end")), StandardInput(Pieces("end")::read).lines(maxLineBytes = null).toList())
    }

    @Test
    fun `a terminal of your own has no lines`() {
        val terminal = object : Terminal {
            override fun out(bytes: ByteArray) = Unit

            override fun err(bytes: ByteArray) = Unit
        }

        assertEquals(emptyList(), terminal.readInLines().toList())
    }
}
