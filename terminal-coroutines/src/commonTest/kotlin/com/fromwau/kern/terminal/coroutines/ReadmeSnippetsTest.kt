package com.fromwau.kern.terminal.coroutines

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.terminal.BROKEN_PIPE_EXIT
import com.fromwau.kern.terminal.Stream
import com.fromwau.kern.terminal.Terminal
import com.fromwau.kern.terminal.WriteError
import com.fromwau.kern.terminal.test.RecordingTerminal
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

private suspend fun writeLines(terminal: Terminal, lines: Flow<String>): EmptyResult<WriteError> {
    val written = terminal.outEach(lines.map { "$it\n" })   // EmptyResult<WriteError>
    return written
}

private suspend fun printLines(terminal: Terminal, count: Int): Int =
    when (val written = terminal.outEach((1..count).asFlow().map { "line $it\n" })) {
        is Result.Success -> 0
        is Result.Error -> if (written.error is WriteError.BrokenPipe) BROKEN_PIPE_EXIT else 1
    }

// The README's snippets, kept here so they compile against the real API and do what the README says.
class ReadmeSnippetsTest {

    @Test
    fun `the quick start prints every line and exits zero`() = runTest {
        val terminal = RecordingTerminal()

        assertEquals(0, printLines(terminal, count = 3))
        assertEquals("line 1\nline 2\nline 3\n", terminal.out)
    }

    @Test
    fun `the quick start exits with the broken pipe code for a closed pipe`() = runTest {
        val terminal = RecordingTerminal()
        terminal.failWith(WriteError.BrokenPipe(Stream.Out))

        assertEquals(BROKEN_PIPE_EXIT, printLines(terminal, count = 3))
    }

    @Test
    fun `the snippet writes each line with a newline`() = runTest {
        val terminal = RecordingTerminal()

        val written = writeLines(terminal, flowOf("one", "two"))

        assertEquals("one\ntwo\n", terminal.out)
        assertEquals(Ok(Unit), written)
    }
}
