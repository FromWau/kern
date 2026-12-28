package com.fromwau.kern.terminal.test

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.terminal.ReadError
import com.fromwau.kern.terminal.Stream
import com.fromwau.kern.terminal.WriteError
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RecordingTerminalTest {

    @Test
    fun `each stream keeps what it was sent`() {
        val terminal = RecordingTerminal()

        terminal.out("a")
        terminal.err("b")
        terminal.out("c")

        assertEquals("ac", terminal.out)
        assertEquals("b", terminal.err)
        assertEquals(Ok(Unit), terminal.writeResult())
    }

    @Test
    fun `writes keeps both streams in the order they were written`() {
        val terminal = RecordingTerminal()

        terminal.out("a")
        terminal.err("b")
        terminal.out("c")
        terminal.err("d")

        assertEquals(
            listOf(Write(Stream.Out, "a"), Write(Stream.Err, "b"), Write(Stream.Out, "c"), Write(Stream.Err, "d")),
            terminal.writes,
        )
        assertEquals("ac", terminal.out)
        assertEquals("bd", terminal.err)
    }

    @Test
    fun `writes leaves out the writes a failed stream lost`() {
        val terminal = RecordingTerminal()
        terminal.out("kept")

        terminal.failWith(WriteError.BrokenPipe(Stream.Out))
        terminal.out("lost")
        terminal.err("still written")

        assertEquals(listOf(Write(Stream.Out, "kept"), Write(Stream.Err, "still written")), terminal.writes)
    }

    @Test
    fun `writes is a snapshot a later write does not change`() {
        val terminal = RecordingTerminal()
        terminal.out("first")

        val before = terminal.writes
        terminal.err("second")

        assertEquals(listOf(Write(Stream.Out, "first")), before)
        assertEquals(listOf(Write(Stream.Out, "first"), Write(Stream.Err, "second")), terminal.writes)
    }

    @Test
    fun `a new recording terminal claims no terminal colour or width`() {
        val terminal = RecordingTerminal()

        assertEquals(0, terminal.columns)
        assertFalse(terminal.ansi)
        assertFalse(terminal.errAnsi)
        assertFalse(terminal.outIsTerminal)
        assertFalse(terminal.errIsTerminal)
    }

    @Test
    fun `it answers what it was built with`() {
        val terminal = RecordingTerminal(
            columns = 100,
            ansi = true,
            errAnsi = true,
            outIsTerminal = true,
            errIsTerminal = true,
        )

        assertEquals(100, terminal.columns)
        assertTrue(terminal.ansi)
        assertTrue(terminal.errAnsi)
        assertTrue(terminal.outIsTerminal)
        assertTrue(terminal.errIsTerminal)
    }

    @Test
    fun `a failed stream loses the writes after the failure and keeps the ones before`() {
        val terminal = RecordingTerminal()
        terminal.out("kept")

        terminal.failWith(WriteError.BrokenPipe(Stream.Out))
        terminal.out(" lost")
        terminal.err("still written")

        assertEquals("kept", terminal.out)
        assertEquals("still written", terminal.err)
    }

    @Test
    fun `lostWrites keeps what a failed stream lost in order while the other stream writes on`() {
        val terminal = RecordingTerminal()

        terminal.failWith(WriteError.BrokenPipe(Stream.Out))
        terminal.out("first")
        terminal.err("still written")
        terminal.out("second")

        assertEquals(listOf(Write(Stream.Out, "first"), Write(Stream.Out, "second")), terminal.lostWrites)
        assertEquals(listOf(Write(Stream.Err, "still written")), terminal.writes)
        assertEquals("", terminal.out)
        assertEquals("still written", terminal.err)
    }

    @Test
    fun `writes made before a stream fails are not lost`() {
        val terminal = RecordingTerminal()
        terminal.err("before")

        terminal.failWith(WriteError.Refused(Stream.Err, SystemCause.NoSpace, 28))
        terminal.err("after")

        assertEquals(listOf(Write(Stream.Err, "after")), terminal.lostWrites)
        assertEquals("before", terminal.err)
    }

    @Test
    fun `lostWrites is a snapshot a later lost write does not change`() {
        val terminal = RecordingTerminal()
        terminal.failWith(WriteError.BrokenPipe(Stream.Out))
        terminal.out("first")

        val before = terminal.lostWrites
        terminal.out("second")

        assertEquals(listOf(Write(Stream.Out, "first")), before)
        assertEquals(listOf(Write(Stream.Out, "first"), Write(Stream.Out, "second")), terminal.lostWrites)
    }

    @Test
    fun `a failure is reported for its own stream`() {
        val terminal = RecordingTerminal()

        terminal.failWith(WriteError.Refused(Stream.Err, SystemCause.NoSpace, 28))

        assertEquals(Err(WriteError.Refused(Stream.Err, SystemCause.NoSpace, 28)), terminal.writeResult())
        assertEquals(Err(WriteError.Refused(Stream.Err, SystemCause.NoSpace, 28)), terminal.writeResult(Stream.Err))
        assertEquals(Ok(Unit), terminal.writeResult(Stream.Out))
    }

    @Test
    fun `a later failure for the same stream replaces the earlier one`() {
        val terminal = RecordingTerminal()

        terminal.failWith(WriteError.BrokenPipe(Stream.Out))
        terminal.failWith(WriteError.Refused(Stream.Out, SystemCause.NoSpace, 28))

        assertEquals(Err(WriteError.Refused(Stream.Out, SystemCause.NoSpace, 28)), terminal.writeResult(Stream.Out))
        assertEquals(Err(WriteError.Refused(Stream.Out, SystemCause.NoSpace, 28)), terminal.writeResult())
    }

    @Test
    fun `the standard output failure comes before the standard error one and neither hides the other`() {
        val terminal = RecordingTerminal()

        terminal.failWith(WriteError.Refused(Stream.Err, SystemCause.NoSpace, 28))
        terminal.failWith(WriteError.BrokenPipe(Stream.Out))

        assertEquals(Err(WriteError.BrokenPipe(Stream.Out)), terminal.writeResult())
        assertEquals(Err(WriteError.Refused(Stream.Err, SystemCause.NoSpace, 28)), terminal.writeResult(Stream.Err))
    }

    @Test
    fun `awaiting the write result answers at once`() = runTest {
        val terminal = RecordingTerminal()
        terminal.failWith(WriteError.BrokenPipe(Stream.Out))

        assertEquals(Err(WriteError.BrokenPipe(Stream.Out)), terminal.awaitWriteResult())
    }

    @Test
    fun `standard input reads the bytes it was built with exactly`() {
        val input = byteArrayOf(
            0xEF.toByte(),
            0xBB.toByte(),
            0xBF.toByte(),
            'a'.code.toByte(),
            0x0D,
            0x0A,
            0xFF.toByte(),
        )
        val terminal = RecordingTerminal(input = input)

        assertContentEquals(input, terminal.readIn().assertSuccess())
    }

    @Test
    fun `standard input is read to its end once`() {
        val terminal = RecordingTerminal(input = "text".encodeToByteArray())

        terminal.readIn().assertSuccess()

        assertContentEquals(ByteArray(0), terminal.readIn().assertSuccess())
    }

    @Test
    fun `standard input past maxBytes is TooLarge and the bytes read so far are gone as from a real one`() {
        val terminal = RecordingTerminal(input = "123456".encodeToByteArray())

        assertEquals(ReadError.TooLarge(4, 5), terminal.readIn(maxBytes = 4).assertError<ReadError.TooLarge>())
        assertContentEquals("6".encodeToByteArray(), terminal.readIn().assertSuccess())
    }

    @Test
    fun `standard input comes in the pieces given and lines join them`() {
        val pieces = listOf("caf\u00C3", "\u00A9\r\nne", "xt\n").map { it.latin1() }
        val terminal = RecordingTerminal(inputPieces = pieces)

        assertEquals(listOf(Ok("caf\u00E9"), Ok("next")), terminal.readInLines().toList())
    }

    @Test
    fun `a read after the lines taken goes on where they stopped`() {
        val terminal = RecordingTerminal(input = "one\ntwo\nthree\n".encodeToByteArray())

        assertEquals(Ok("one"), terminal.readInLines().first())
        assertContentEquals("two\nthree\n".encodeToByteArray(), terminal.readIn().assertSuccess())
    }

    @Test
    fun `standard input reads as NUL records through the same code as lines`() {
        val pieces = listOf(byteArrayOf(0x61, 0, 0xE9.toByte()), byteArrayOf(0, 0x62))
        val terminal = RecordingTerminal(inputPieces = pieces)

        val records = terminal.readInRecords(separator = 0).map { it.assertSuccess().encodedBytes().toList() }

        assertEquals(listOf(listOf<Byte>(0x61), listOf(0xE9.toByte()), listOf<Byte>(0x62)), records.toList())
    }

    @Test
    fun `standard input reads as NUL records with their separator through the same code`() {
        val pieces = listOf(byteArrayOf(0x61, 0, 0xE9.toByte()), byteArrayOf(0, 0x62))
        val terminal = RecordingTerminal(inputPieces = pieces)

        val records = terminal
            .readInRecordsWithSeparator(separator = 0)
            .map { it.assertSuccess().encodedBytes().toList() }

        assertEquals(listOf(listOf<Byte>(0x61, 0), listOf(0xE9.toByte(), 0), listOf<Byte>(0x62)), records.toList())
    }

    @Test
    fun `a failed read ends the lines with the error it was told`() {
        val terminal = RecordingTerminal(input = "one\n".encodeToByteArray())

        terminal.failWith(ReadError.Refused(SystemCause.InputOutput, 5))

        assertEquals(listOf(Err(ReadError.Refused(SystemCause.InputOutput, 5))), terminal.readInLines().toList())
    }

    @Test
    fun `a failed read reports the error it was told`() {
        val terminal = RecordingTerminal(input = "text".encodeToByteArray())

        terminal.failWith(ReadError.IsADirectory)

        terminal.readIn().assertError<ReadError.IsADirectory>()
        assertEquals(Ok(Unit), terminal.writeResult())
    }

    @Test
    fun `standard input is a terminal when built as one`() {
        assertTrue(RecordingTerminal(inIsTerminal = true).inIsTerminal)
        assertFalse(RecordingTerminal().inIsTerminal)
        assertTrue(RecordingTerminal(isLinuxConsole = true).isLinuxConsole)
        assertFalse(RecordingTerminal().isLinuxConsole)
    }

    @Test
    fun `bytes are kept exactly and read as UTF-8 in the text`() {
        val terminal = RecordingTerminal()

        terminal.out("café\u0000".latin1())
        terminal.err("xÿ".latin1())

        assertContentEquals("café\u0000".latin1(), terminal.outBytes)
        assertContentEquals("xÿ".latin1(), terminal.errBytes)
        assertEquals("caf�\u0000", terminal.out)
        assertEquals("x�", terminal.err)
    }

    @Test
    fun `a name is written as its encoded bytes`() {
        val terminal = RecordingTerminal()

        terminal.out(OsString("café"))
        terminal.err(OsString("n"))

        assertContentEquals("café".encodeToByteArray(), terminal.outBytes)
        assertEquals("café", terminal.out)
        assertEquals("n", terminal.err)
    }

    @Test
    fun `text and bytes join on one stream so a character split across writes comes whole`() {
        val terminal = RecordingTerminal()
        val split = "é".encodeToByteArray()

        terminal.out("a")
        terminal.out(split.copyOfRange(0, 1))
        terminal.out(split.copyOfRange(1, 2))

        assertEquals("aé", terminal.out)
        assertEquals(
            listOf(
                Write(Stream.Out, "a"),
                Write(Stream.Out, split.copyOfRange(0, 1)),
                Write(Stream.Out, split.copyOfRange(1, 2)),
            ),
            terminal.writes,
        )
    }

    @Test
    fun `a write of text and one of its UTF-8 bytes are the same write`() {
        val write = Write(Stream.Err, "café".encodeToByteArray())

        assertEquals(Write(Stream.Err, "café"), write)
        assertEquals(Write(Stream.Err, "café").hashCode(), write.hashCode())
        assertEquals("café", write.text)
    }

    @Test
    fun `the bytes of a write are a copy`() {
        val bytes = "ab".latin1()
        val terminal = RecordingTerminal()

        terminal.out(bytes)
        bytes[0] = 'z'.code.toByte()
        terminal.writes.single().bytes[1] = 'z'.code.toByte()

        assertEquals("ab", terminal.out)
        assertContentEquals("ab".latin1(), terminal.writes.single().bytes)
    }

    @Test
    fun `bytes written to a failed stream are lost`() {
        val terminal = RecordingTerminal()
        terminal.failWith(WriteError.BrokenPipe(Stream.Out))

        terminal.out("xÿ".latin1())

        assertContentEquals(ByteArray(0), terminal.outBytes)
        assertEquals(listOf(Write(Stream.Out, "xÿ".latin1())), terminal.lostWrites)
    }

    /** Each char as the one byte of its code: a test's way to write bytes that are no UTF-8 on their own. */
    private fun String.latin1(): ByteArray = ByteArray(length) { this[it].code.toByte() }

    // Built from codes: Kotlin/JS writes a lone surrogate in a string literal into its output as `?`.
    @Test
    fun `writes of different halves of a surrogate pair do not print alike`() {
        val writes = listOf(0xD800, 0xD801).map { Write(Stream.Out, Char(it).toString()) }

        assertEquals("Write(stream=Out, bytes=[-19, -96, -128])", writes[0].toString())
        assertEquals("Write(stream=Out, bytes=[-19, -96, -127])", writes[1].toString())
    }
}
