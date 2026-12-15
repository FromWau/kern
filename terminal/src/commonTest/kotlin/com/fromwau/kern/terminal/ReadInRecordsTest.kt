package com.fromwau.kern.terminal

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class ReadInRecordsTest {
    /** Standard input handing out [pieces] one read each, then its end, counting the reads in [reads]. */
    private class Pieces(vararg pieces: ByteArray) {
        private val remaining = ArrayDeque(pieces.toList())
        var reads = 0

        fun read(buffer: ByteArray): Result<Int, ReadError> {
            reads++
            val piece = remaining.removeFirstOrNull() ?: return Ok(0)
            piece.copyInto(buffer)
            return Ok(piece.size)
        }
    }

    private fun nul(text: String): ByteArray = text.replace('0', '\u0000').encodeToByteArray()

    private fun StandardInput.nulRecords(maxRecordBytes: Int? = null) = records(0, maxRecordBytes).toList()

    @Test
    fun `the separator is left out and a last record needs none`() {
        assertEquals(
            listOf(Ok(OsString("a")), Ok(OsString("b")), Ok(OsString("c"))),
            StandardInput(Pieces(nul("a0b"), nul("0c"))::read).nulRecords(),
        )
        assertEquals(listOf(Ok(OsString("a"))), StandardInput(Pieces(nul("a0"))::read).nulRecords())
    }

    @Test
    fun `an empty input has no record`() {
        assertEquals(emptyList(), StandardInput(Pieces()::read).nulRecords())
    }

    @Test
    fun `two separators in a row hold an empty record`() {
        assertEquals(
            listOf(Ok(OsString("a")), Ok(OsString("")), Ok(OsString("b"))),
            StandardInput(Pieces(nul("a00b0"))::read).nulRecords(),
        )
    }

    @Test
    fun `a record that is not UTF-8 comes with its exact bytes and a newline stays in its record`() {
        val name = byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte(), 0x0A, 0x0D)
        val input = StandardInput(Pieces(name + nul("0next0"))::read)

        val records = input.nulRecords().map { it.assertSuccess() }

        assertContentEquals(name, records[0].encodedBytes())
        assertEquals(OsString("next"), records[1])
        assertEquals(2, records.size)
    }

    @Test
    fun `a record past maxRecordBytes is TooLarge and the last item`() {
        val input = StandardInput(Pieces(nul("ok0too long0after0"))::read)

        assertEquals(
            listOf(Ok(OsString("ok")), Err(ReadError.TooLarge(limitBytes = 5, atLeastBytes = 8))),
            input.nulRecords(maxRecordBytes = 5),
        )
    }

    @Test
    fun `a failed read is the last item after the records before it`() {
        val pieces = Pieces(nul("one0part"))
        val failure = ReadError.Refused(SystemCause.InputOutput, 5)
        val input = StandardInput { buffer -> if (pieces.reads == 0) pieces.read(buffer) else Err(failure) }

        assertEquals(listOf(Ok(OsString("one")), Err(failure)), input.nulRecords())
    }

    @Test
    fun `the first record of an input that never ends comes after one read`() {
        var reads = 0
        val endless = StandardInput { buffer ->
            reads++
            for (index in buffer.indices) buffer[index] = if (index % 2 == 0) 'y'.code.toByte() else 0
            Ok(buffer.size)
        }

        assertEquals(Ok(OsString("y")), endless.records(0, null).first())
        assertEquals(1, reads)
    }

    @Test
    fun `records lines and readIn go on where the last stopped`() {
        val input = StandardInput(Pieces(nul("head\nname0more0rest"))::read)

        assertEquals(Ok("head"), input.lines(maxLineBytes = null).first())
        assertEquals(Ok(OsString("name")), input.records(0, null).first())
        assertContentEquals(nul("more0rest"), input.readAll(maxBytes = null).assertSuccess())
    }

    @Test
    fun `a terminal of your own has no records`() {
        val terminal = object : Terminal {
            override fun out(bytes: ByteArray) = Unit

            override fun err(bytes: ByteArray) = Unit
        }

        assertEquals(emptyList(), terminal.readInRecords(0).toList())
    }

    @Test
    fun `a platform terminal reads records from its standard input`() {
        val terminal = PlatformIo(
            writeOut = {},
            writeErr = {},
            isTty = { false },
            width = { null },
            ansiCapable = { false },
            readInChunk = Pieces(nul("a0b"))::read,
        ).toTerminal()

        assertEquals(listOf(Ok(OsString("a")), Ok(OsString("b"))), terminal.readInRecords(0).toList())
    }

    private fun StandardInput.keptNulRecords() = recordsWithSeparator(0, null)
        .map { record -> record.assertSuccess().encodedBytes().toList() }
        .toList()

    private fun bytesOf(vararg records: String) = records.map { nul(it).toList() }

    @Test
    fun `with its separator each record ends with it and a last record without one comes without one`() {
        assertEquals(bytesOf("a0", "b"), StandardInput(Pieces(nul("a0b"))::read).keptNulRecords())
        assertEquals(bytesOf("a0", "b0"), StandardInput(Pieces(nul("a0"), nul("b0"))::read).keptNulRecords())
    }

    @Test
    fun `with its separator an empty input has no record and two separators are two records`() {
        assertEquals(emptyList(), StandardInput(Pieces()::read).keptNulRecords())
        assertEquals(bytesOf("0", "0"), StandardInput(Pieces(nul("00"))::read).keptNulRecords())
    }

    @Test
    fun `a record with its separator that is not UTF-8 comes with its exact bytes`() {
        val name = byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte(), 0x0A, 0x0D, 0)

        assertEquals(listOf(name.toList()), StandardInput(Pieces(name)::read).keptNulRecords())
    }

    @Test
    fun `a record with its separator past maxRecordBytes not counting the separator is TooLarge and the last item`() {
        val input = StandardInput(Pieces(nul("abcde0too long0after0"))::read)

        assertEquals(
            listOf(
                Ok(OsString(nul("abcde0").decodeToString())),
                Err(ReadError.TooLarge(limitBytes = 5, atLeastBytes = 8)),
            ),
            input.recordsWithSeparator(0, maxRecordBytes = 5).toList(),
        )
    }

    @Test
    fun `a failed read is the last item after the records with their separator before it`() {
        val pieces = Pieces(nul("one0part"))
        val failure = ReadError.Refused(SystemCause.InputOutput, 5)
        val input = StandardInput { buffer -> if (pieces.reads == 0) pieces.read(buffer) else Err(failure) }

        assertEquals(
            listOf(Ok(OsString(nul("one0").decodeToString())), Err(failure)),
            input.recordsWithSeparator(0, null).toList(),
        )
    }

    @Test
    fun `a terminal of your own has no records with their separator`() {
        val terminal = object : Terminal {
            override fun out(bytes: ByteArray) = Unit

            override fun err(bytes: ByteArray) = Unit
        }

        assertEquals(emptyList(), terminal.readInRecordsWithSeparator(0).toList())
    }

    @Test
    fun `a platform terminal reads records with their separator from its standard input`() {
        val terminal = PlatformIo(
            writeOut = {},
            writeErr = {},
            isTty = { false },
            width = { null },
            ansiCapable = { false },
            readInChunk = Pieces(nul("a0"), nul("b"))::read,
        ).toTerminal()

        val records = terminal.readInRecordsWithSeparator(0).map { it.assertSuccess().encodedBytes().toList() }.toList()

        assertEquals(bytesOf("a0", "b"), records)
    }
}
