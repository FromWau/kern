package com.fromwau.kern.terminal

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import kotlin.test.Test
import kotlin.test.assertEquals

class WideInputTest {
    /** Console reads handing out [reads] one each as UTF-16 text, then nothing. */
    private fun console(vararg reads: String): (CharArray) -> Result<Int, ReadError> {
        val remaining = ArrayDeque(reads.toList())
        return { chars ->
            val text = remaining.removeFirstOrNull() ?: ""
            text.toCharArray().copyInto(chars)
            Ok(text.length)
        }
    }

    /** Every byte [input] hands out, read [size] at a time, up to its end. */
    private fun bytesOf(input: WideInput, size: Int = 64): Result<ByteArray, ReadError> {
        val buffer = ByteArray(size)
        var bytes = ByteArray(0)
        while (true) {
            val count = when (val read = input.read(buffer)) {
                is Result.Success -> read.value
                is Result.Error -> return read
            }
            if (count == 0) return Ok(bytes)
            bytes += buffer.copyOf(count)
        }
    }

    @Test
    fun `typed text comes as UTF-8 bytes`() = assertEquals(
        "café 日本\r\n",
        (bytesOf(WideInput(console("café 日本\r\n"))) as Result.Success).value.decodeToString(),
    )

    @Test
    fun `a surrogate pair split between two reads comes whole`() {
        val pair = "😀"
        val read = bytesOf(WideInput(console("a${pair[0]}", "${pair[1]}b\r\n")))

        assertEquals("a${pair}b\r\n", (read as Result.Success).value.decodeToString())
    }

    @Test
    fun `the first half of a pair at the end of the input comes as the replacement character`() {
        val read = bytesOf(WideInput(console("a${Char(0xD83D)}")))

        val replacement = listOf(0xEF, 0xBF, 0xBD).map(Int::toByte)
        assertEquals(listOf('a'.code.toByte()) + replacement, (read as Result.Success).value.toList())
    }

    @Test
    fun `the end after a lone first half of a pair comes without another console read`() {
        val reads = ArrayDeque(listOf("a${Char(0xD83D)}", "", "typed after the end"))
        var calls = 0
        val input = WideInput { chars ->
            calls++
            val text = reads.removeFirstOrNull() ?: ""
            text.toCharArray().copyInto(chars)
            Ok(text.length)
        }

        val read = bytesOf(input)

        val replacement = listOf(0xEF, 0xBF, 0xBD).map(Int::toByte)
        assertEquals(listOf('a'.code.toByte()) + replacement, (read as Result.Success).value.toList())
        assertEquals(2, calls)
    }

    @Test
    fun `more bytes than the buffer holds come over several reads`() {
        val text = "é".repeat(100)

        assertEquals(text, (bytesOf(WideInput(console(text)), size = 7) as Result.Success).value.decodeToString())
    }

    @Test
    fun `a read that starts with Ctrl-Z ends the input`() {
        val read = bytesOf(WideInput(console("one\r\n", "\u001A\r\n", "after\r\n")))

        assertEquals("one\r\n", (read as Result.Success).value.decodeToString())
    }

    @Test
    fun `a failed console read is the error of the read`() {
        val input = WideInput { Err(ReadError.Refused(SystemCause.InputOutput, 5)) }

        assertEquals(Err(ReadError.Refused(SystemCause.InputOutput, 5)), input.read(ByteArray(8)))
    }
}
