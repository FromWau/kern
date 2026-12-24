package com.fromwau.kern.terminal

import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.terminal.test.RecordingTerminal
import kotlin.test.Test
import kotlin.test.assertEquals

class TerminalDefaultsTest {

    @Test
    fun `the block after writes runs at once with the write result`() {
        val terminal = RecordingTerminal()
        val answers = mutableListOf<EmptyResult<WriteError>>()

        terminal.afterWrites { answers += it }
        terminal.failWith(WriteError.BrokenPipe(Stream.Out))
        terminal.afterWrites { answers += it }

        assertEquals(listOf<EmptyResult<WriteError>>(Ok(Unit), Err(WriteError.BrokenPipe(Stream.Out))), answers)
    }

    @Test
    fun `a terminal that writes only bytes gets text as UTF-8 and names as their bytes`() {
        val written = mutableListOf<String>()
        val terminal = object : Terminal {
            override fun out(bytes: ByteArray) {
                written += "out:" + bytes.joinToString(" ") { (it.toInt() and 0xFF).toString(16) }
            }

            override fun err(bytes: ByteArray) {
                written += "err:" + bytes.joinToString(" ") { (it.toInt() and 0xFF).toString(16) }
            }
        }

        terminal.out("é")
        // Built from its code: Kotlin/JS writes a literal lone surrogate into its output as `?`.
        terminal.err("${Char(0xD800)}")
        terminal.out(OsString.fromEncodedBytesOrNull(byteArrayOf(0x61)) ?: error("not a name"))

        assertEquals(listOf("out:c3 a9", "err:ed a0 80", "out:61"), written)
    }
}
