package com.fromwau.kern.terminal.test

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.terminal.BROKEN_PIPE_EXIT
import com.fromwau.kern.terminal.ReadError
import com.fromwau.kern.terminal.Stream
import com.fromwau.kern.terminal.Terminal
import com.fromwau.kern.terminal.WriteError
import com.fromwau.kern.terminal.err
import com.fromwau.kern.terminal.red
import com.fromwau.kern.terminal.shellQuoted
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

private fun sayHello(terminal: Terminal, name: String) {
    terminal.out("hello, ${name.shellQuoted()}\n")
}

// Not in the README: the code under test.
private fun report(terminal: Terminal, missing: String) {
    terminal.err(red("$missing is missing\n"))
}

// Not in the README: the code under test for the order snippet.
private fun copy(terminal: Terminal, files: List<String>) {
    for (file in files) {
        if (file.startsWith("missing")) terminal.err("error: $file is missing\n") else terminal.out("copied $file\n")
    }
}

// Not in the README: the code under test for the standard input snippets.
private fun greet(terminal: Terminal) {
    when (val read = terminal.readIn()) {
        is Result.Success -> terminal.out("hello, ${read.value.decodeToString().trim()}\n")
        is Result.Error -> if (read.error == ReadError.IsADirectory) {
            terminal.err("error: standard input is a directory\n")
        } else {
            terminal.err("error: cannot read standard input\n")
        }
    }
}

// Not in this README: the code under test for the bytes snippet, from kern:terminal's README.
private fun sortNames(terminal: Terminal) {
    val names = mutableListOf<OsString>()
    for (record in terminal.readInRecords(separator = 0)) names += record.getOrElse { return }
    for (name in names.sorted()) {
        terminal.out(name)
        terminal.out(byteArrayOf(0))
    }
}

// Not in this README: the failure handling from kern:terminal's Failed writes page, which a snippet here calls.
private suspend fun finish(terminal: Terminal): Int = exitCode(terminal, terminal.awaitWriteResult())

private fun exitCode(terminal: Terminal, written: EmptyResult<WriteError>): Int =
    when (written) {
        is Result.Success -> 0
        is Result.Error -> when (val error = written.error) {
            is WriteError.BrokenPipe -> BROKEN_PIPE_EXIT
            is WriteError.Refused -> cannotWrite(terminal, error.stream, describe(error.cause, error.errno))
            is WriteError.Unknown -> cannotWrite(terminal, error.stream, error.cause?.message ?: "unknown failure")
        }
    }

private fun cannotWrite(terminal: Terminal, stream: Stream, why: String): Int {
    val name = if (stream == Stream.Out) "standard output" else "standard error"
    terminal.err("error: cannot write to $name: $why\n")
    return 1
}

private fun describe(cause: SystemCause, errno: Int?): String = when (cause) {
    SystemCause.NoSpace -> "no space left on the device"
    SystemCause.BadDescriptor -> "it is closed"
    SystemCause.FileTooLarge -> "the file is too large"
    SystemCause.InputOutput -> "an input/output error"
    else -> "the system refused ($cause, errno $errno)"
}

// The README's snippets, kept here so they compile against the real API and do what the README says.
class ReadmeSnippetsTest {

    @Test
    fun `the quick start test sees a name with a space quoted on standard output`() {
        val terminal = RecordingTerminal()

        sayHello(terminal, "Ada Lovelace")

        assertEquals("hello, 'Ada Lovelace'\n", terminal.out)
        assertEquals("", terminal.err)
    }

    @Test
    fun `a missing file is reported in red`() {
        val terminal = RecordingTerminal(errAnsi = true)

        report(terminal, missing = "notes.txt")

        assertEquals("", terminal.out)
        assertEquals("${Char(27)}[31mnotes.txt is missing${Char(27)}[0m\n", terminal.err)
    }

    @Test
    fun `a closed pipe exits with the broken pipe code`() = runTest {
        val terminal = RecordingTerminal()
        terminal.failWith(WriteError.BrokenPipe(Stream.Out))

        terminal.out("lost\n")

        assertEquals(BROKEN_PIPE_EXIT, finish(terminal))
        assertEquals("", terminal.out)
    }

    @Test
    fun `a full standard error still exits 1 and tries to say why`() = runTest {
        val terminal = RecordingTerminal()
        terminal.failWith(WriteError.Refused(Stream.Err, SystemCause.NoSpace, errno = 28))

        assertEquals(1, finish(terminal))
        assertEquals("", terminal.err)
        assertEquals(
            listOf(Write(Stream.Err, "error: cannot write to standard error: no space left on the device\n")),
            terminal.lostWrites,
        )
    }

    @Test
    fun `an error shows between the progress lines around it`() {
        val terminal = RecordingTerminal()

        copy(terminal, listOf("a.txt", "missing.txt", "b.txt"))

        assertEquals(
            listOf(
                Write(Stream.Out, "copied a.txt\n"),
                Write(Stream.Err, "error: missing.txt is missing\n"),
                Write(Stream.Out, "copied b.txt\n"),
            ),
            terminal.writes,
        )
    }

    @Test
    fun `the piped name is greeted`() {
        val terminal = RecordingTerminal(input = "kern\n".encodeToByteArray())

        greet(terminal)

        assertEquals("hello, kern\n", terminal.out)
    }

    @Test
    fun `a directory as standard input is reported`() {
        val terminal = RecordingTerminal()
        terminal.failWith(ReadError.IsADirectory)

        greet(terminal)

        assertEquals("error: standard input is a directory\n", terminal.err)
    }

    @Test
    fun `names go back out each with its NUL`() {
        val terminal = RecordingTerminal(input = byteArrayOf(0x62, 0, 0x61, 0))

        sortNames(terminal)

        assertContentEquals(byteArrayOf(0x61, 0, 0x62, 0), terminal.outBytes)
    }
}
