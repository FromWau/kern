package com.fromwau.kern.terminal

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.text.encodeUtf8

private const val CTRL_Z = '\u001A'
private const val WIDE_CHUNK = 4096

/**
 * Standard input read as UTF-16 text, as a Windows console hands out what is typed, given out as UTF-8 bytes. A read
 * that starts with Ctrl-Z ends the input, as the console's own programs take it.
 */
internal class WideInput(private val readChars: (CharArray) -> Result<Int, ReadError>) {
    private val chars = CharArray(WIDE_CHUNK)
    private var pending = ByteArray(0)
    private var taken = 0

    // A pair's first half at the end of one read waits for its second half in the next.
    private var highSurrogate: Char? = null

    // The end that turned a lone first half into U+FFFD is still owed once those bytes are out.
    private var endOwed = false

    /** Moves the next bytes into [buffer]: how many, 0 at the end of the input, or why the read failed. */
    fun read(buffer: ByteArray): Result<Int, ReadError> {
        while (taken == pending.size) {
            if (endOwed) {
                endOwed = false
                return Ok(0)
            }
            val count = when (val read = readChars(chars)) {
                is Result.Success -> read.value
                is Result.Error -> return read
            }
            val lone = highSurrogate
            if (count == 0 && lone != null) {
                // Its second half never comes, and alone it encodes as U+FFFD.
                pending = lone.toString().encodeUtf8()
                taken = 0
                highSurrogate = null
                endOwed = true
                continue
            }
            if (count == 0 || highSurrogate == null && chars[0] == CTRL_Z) return Ok(0)
            var text = (highSurrogate?.toString() ?: "") + chars.concatToString(0, count)
            highSurrogate = text.last().takeIf { it.isHighSurrogate() }
            if (highSurrogate != null) text = text.dropLast(1)
            pending = text.encodeUtf8()
            taken = 0
        }
        val count = minOf(buffer.size, pending.size - taken)
        pending.copyInto(buffer, 0, taken, taken + count)
        taken += count
        return Ok(count)
    }
}
