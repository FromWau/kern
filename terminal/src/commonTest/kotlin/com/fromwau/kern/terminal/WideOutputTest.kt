package com.fromwau.kern.terminal

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WideOutputTest {
    /** A console taking at most [limit] chars a call, keeping what it took and how many each call asked for. */
    private class Console(private val limit: Int = Int.MAX_VALUE) {
        val text = StringBuilder()
        val asked = mutableListOf<Int>()

        fun write(chars: CharArray, from: Int, count: Int): Result<Int, WriteError> {
            asked += count
            val taken = minOf(count, limit)
            text.appendRange(chars, from, from + taken)
            return Ok(taken)
        }
    }

    @Test
    fun `a console that takes part of the text is asked again for the rest`() {
        val console = Console(limit = 3)
        assertNull(writeWide("café 日本", Stream.Out, console::write))
        assertEquals("café 日本", console.text.toString())
    }

    @Test
    fun `long text goes out in chunks that never split a surrogate pair`() {
        val text = "a".repeat(WIDE_WRITE_CHUNK - 1) + "😀" + "b".repeat(WIDE_WRITE_CHUNK)
        val console = Console()
        assertNull(writeWide(text, Stream.Out, console::write))
        assertEquals(text, console.text.toString())
        assertEquals(listOf(WIDE_WRITE_CHUNK - 1, WIDE_WRITE_CHUNK, 2), console.asked)
    }

    @Test
    fun `an unpaired surrogate goes out as the replacement character as it does in UTF-8`() {
        val console = Console()
        assertNull(writeWide("a${Char(0xD800)}b", Stream.Out, console::write))
        assertEquals("a�b", console.text.toString())
    }

    @Test
    fun `the first refusal ends the writing and is answered`() {
        val refused = WriteError.Refused(Stream.Err, SystemCause.Other, 6)
        var calls = 0
        val error = writeWide("x".repeat(WIDE_WRITE_CHUNK + 1), Stream.Err) { _, _, _ ->
            calls++
            Err(refused)
        }
        assertEquals(refused to 1, error to calls)
    }

    @Test
    fun `a console that takes nothing and refuses nothing is a write of zero`() {
        assertEquals(
            WriteError.Refused(Stream.Out, SystemCause.WriteZero, null),
            writeWide("text", Stream.Out) { _, _, _ -> Ok(0) },
        )
    }

    @Test
    fun `a failed console write keeps its Win32 error and the cause Windows gives it`() {
        assertEquals(WriteError.Refused(Stream.Out, SystemCause.NoResources, 8), consoleWriteErrorOf(Stream.Out, 8u))
        assertEquals(WriteError.Refused(Stream.Err, SystemCause.Other, 6), consoleWriteErrorOf(Stream.Err, 6u))
        assertEquals(WriteError.Unknown(Stream.Out), consoleWriteErrorOf(Stream.Out, 0u))
    }

    @Test
    fun `empty text asks the console nothing`() {
        val console = Console()
        assertNull(writeWide("", Stream.Out, console::write))
        assertEquals(emptyList(), console.asked)
    }

    @Test
    fun `a write that ends well after another one failed leaves the failure`() {
        val refused = WriteError.Refused(Stream.Out, SystemCause.Other, 6)
        var isFailing = false
        lateinit var output: WideOutput
        output = WideOutput(Stream.Out) { _, _, count ->
            if (isFailing) return@WideOutput Err(refused)
            // As another thread's write would, which nothing keeps from running meanwhile.
            isFailing = true
            output.write("other".encodeToByteArray())
            Ok(count)
        }

        output.write("text".encodeToByteArray())

        assertEquals(refused, output.failure)
    }
}
