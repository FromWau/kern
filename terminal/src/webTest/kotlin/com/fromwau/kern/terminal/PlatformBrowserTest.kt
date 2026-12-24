package com.fromwau.kern.terminal

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import kotlin.test.Test
import kotlin.test.assertEquals

@JsName("console")
private external object Console {
    var log: (String) -> Unit
    var error: (String) -> Unit
}

class PlatformBrowserTest {
    @Test
    fun `each write is one call of the console without the newline that ends it`() {
        val printed = mutableListOf<String>()
        val log = Console.log
        val error = Console.error
        Console.log = { printed += "log $it" }
        Console.error = { printed += "error $it" }
        val terminal = defaultTerminal()
        val written = try {
            terminal.out("a\nb\n")
            terminal.err("c\n")
            terminal.writeResult()
        } finally {
            Console.log = log
            Console.error = error
        }

        assertEquals(listOf("log a\nb", "error c"), printed)
        assertEquals(Ok(Unit), written)
    }

    @Test
    fun `a browser console is no terminal and has no input`() {
        val io = platformIo()

        assertEquals(listOf(false, false, false), listOf(io.isTty(), io.errIsTty(), io.ansiCapable()))
        assertEquals(null, io.width())
        assertEquals(Err(ReadError.Unavailable), io.readInChunk(ByteArray(1)))
    }
}
