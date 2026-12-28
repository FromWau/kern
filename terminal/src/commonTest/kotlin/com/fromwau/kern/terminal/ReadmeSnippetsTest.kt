package com.fromwau.kern.terminal

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.toEscapedString
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.terminal.test.RecordingTerminal
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val ESC = Char(27)

// Handed a terminal rather than calling defaultTerminal(), so a test run prints nothing to the real console.
private fun report(terminal: Terminal, saved: List<String>, missing: String) {
    for (name in saved) terminal.out(green("saved ") + name.shellQuoted() + "\n")
    terminal.err(red("error: ", bold(missing.shellQuoted()), " is missing\n"))
}

private fun writing(terminal: Terminal) {
    terminal.out("hello\n")
    terminal.err("something went wrong\n")
}

private fun colour(terminal: Terminal, path: String) {
    terminal.err(red("error: ", bold(path), " is missing\n"))
}

private fun terminalFor(colorOption: String): Terminal {
    val terminal = when (colorOption) {
        "always" -> defaultTerminal().withAnsi(out = true, err = true)
        "never" -> defaultTerminal().withAnsi(out = false, err = false)
        else -> defaultTerminal()
    }
    return terminal
}

private fun layoutWidth(terminal: Terminal): Int {
    val width = if (terminal.outIsTerminal) terminal.columns else 0 // 0: do not wrap
    return width
}

private fun borderFor(terminal: Terminal): String {
    val border = if (terminal.isLinuxConsole) "+--+" else "╭──╮"
    return border
}

// The README's main, handing the exit code to [exit] instead of ending the test process.
private fun mainExitingWith(terminal: Terminal, exit: (Int) -> Unit) {
    terminal.out("done\n")
    terminal.afterWrites { written -> exit(exitCode(terminal, written)) }
}

fun exitCode(terminal: Terminal, written: EmptyResult<WriteError>): Int =
    when (written) {
        is Result.Success -> 0
        is Result.Error -> when (val error = written.error) {
            is WriteError.BrokenPipe -> BROKEN_PIPE_EXIT
            is WriteError.Refused -> cannotWrite(terminal, error.stream, describe(error.cause, error.errno))
            is WriteError.Unknown -> cannotWrite(terminal, error.stream, error.cause?.message ?: "unknown failure")
        }
    }

fun cannotWrite(terminal: Terminal, stream: Stream, why: String): Int {
    val name = if (stream == Stream.Out) "standard output" else "standard error"
    terminal.err("error: cannot write to $name: $why\n")
    return 1
}

fun describe(cause: SystemCause, errno: Int?): String = when (cause) {
    SystemCause.NoSpace -> "no space left on the device"
    SystemCause.BadDescriptor -> "it is closed"
    SystemCause.FileTooLarge -> "the file is too large"
    SystemCause.InputOutput -> "an input/output error"
    else -> "the system refused ($cause, errno $errno)"
}

private fun export(terminal: Terminal, tables: List<String>, render: (String) -> String) {
    for (table in tables) {
        if (terminal.writeResult(Stream.Out) is Result.Error) return
        terminal.out(render(table))
    }
}

// The README's streaming main, with the lines and the exit code handed in.
private fun streamingMainExitingWith(terminal: Terminal, lines: Sequence<String>, exit: (Int) -> Unit) {
    terminal.outEach(lines) { written -> exit(exitCode(terminal, written)) }
}

private fun failingTerminal(): RecordingTerminal {
    val terminal = RecordingTerminal()
    terminal.failWith(WriteError.BrokenPipe(Stream.Out))
    terminal.failWith(WriteError.Refused(Stream.Err, SystemCause.NoSpace, errno = 28))
    return terminal
}

fun readConfig(terminal: Terminal): String? {
    if (terminal.inIsTerminal) {
        terminal.err("error: pipe the config in, as in: app < config.txt\n")
        return null
    }
    val bytes = terminal.readIn(maxBytes = 1_048_576).getOrElse { error ->
        terminal.err("error: cannot read standard input: ${describe(error)}\n")
        return null
    }
    return bytes.decodeToString()
}

fun firstLine(terminal: Terminal): Int {
    val first = terminal.readInLines().firstOrNull() ?: return 0
    val line = first.getOrElse { error ->
        terminal.err("error: cannot read standard input: ${describe(error)}\n")
        return 1
    }
    terminal.out("$line\n")
    return 0
}

fun listNames(terminal: Terminal): Int {
    for (record in terminal.readInRecords(separator = 0, maxRecordBytes = 4096)) {
        val name = record.getOrElse { error ->
            terminal.err("error: cannot read standard input: ${describe(error)}\n")
            return 1
        }
        terminal.out(name.toEscapedString() + "\n")
    }
    return 0
}

fun sortNames(terminal: Terminal): Int {
    val names = mutableListOf<OsString>()
    for (record in terminal.readInRecords(separator = 0)) {
        names += record.getOrElse { error ->
            terminal.err("error: cannot read standard input: ${describe(error)}\n")
            return 1
        }
    }
    for (name in names.sorted()) {
        terminal.out(name)
        terminal.out(byteArrayOf(0))
    }
    return 0
}

fun firstNames(terminal: Terminal): Int {
    for (record in terminal.readInRecordsWithSeparator(separator = 0).take(10)) {
        val name = record.getOrElse { error ->
            terminal.err("error: cannot read standard input: ${describe(error)}\n")
            return 1
        }
        terminal.out(name)
    }
    return 0
}

fun describe(error: ReadError): String = when (error) {
    ReadError.IsADirectory -> "it is a directory"
    is ReadError.TooLarge -> "it holds more than ${error.limitBytes} bytes"
    ReadError.Unavailable -> "there is none here"
    is ReadError.Refused -> describe(error.cause, error.errno)
    is ReadError.Unknown -> error.cause?.message ?: "unknown failure"
}

/** A terminal with a config piped in, and one whose read fails. */
private data class ReadingTerminals(val piped: RecordingTerminal, val broken: RecordingTerminal)

private fun readingTerminals(): ReadingTerminals {
    val piped = RecordingTerminal(input = "name = \"kern\"\n".encodeToByteArray())
    val broken = RecordingTerminal()
    broken.failWith(ReadError.IsADirectory)
    return ReadingTerminals(piped, broken)
}

suspend fun finish(terminal: Terminal): Int = exitCode(terminal, terminal.awaitWriteResult())

class Recorder : Terminal {
    val written = StringBuilder()
    override fun out(bytes: ByteArray) { written.append(bytes.decodeToString()) }
    override fun err(bytes: ByteArray) = Unit
}

// The snippets of the README and its docs pages, kept here so they compile against the real API and do what the README says.
class ReadmeSnippetsTest {

    @Test
    fun `the quick start prints quoted names plain when the streams take no colour`() {
        val terminal = RecordingTerminal()
        report(terminal, saved = listOf("notes.txt", "my photo.jpg"), missing = "old.txt")

        assertEquals("saved notes.txt\nsaved 'my photo.jpg'\n", terminal.out)
        assertEquals("error: old.txt is missing\n", terminal.err)
    }

    @Test
    fun `the quick start colours each stream that takes colour`() {
        val terminal = RecordingTerminal(ansi = true, errAnsi = true)
        report(terminal, saved = listOf("my photo.jpg"), missing = "old.txt")

        assertEquals("$ESC[32msaved $ESC[0m'my photo.jpg'\n", terminal.out)
        assertEquals("$ESC[31merror: $ESC[1mold.txt$ESC[0m$ESC[31m is missing$ESC[0m\n", terminal.err)
    }

    @Test
    fun `writing sends each line to its own stream`() {
        val terminal = RecordingTerminal()
        writing(terminal)
        assertEquals("hello\n", terminal.out)
        assertEquals("something went wrong\n", terminal.err)
    }

    @Test
    fun `a caret padded by display columns stands under a character after wide ones`() {
        val line = "\u65E5\u672C x"
        val column = 3
        val caret = " ".repeat(line.take(column).displayColumns()) + "^"

        assertEquals("     ^", caret)
    }

    @Test
    fun `a name you do not control prints quoted as GNU quotes it`() {
        val terminal = RecordingTerminal()
        val name = "evil\u001B[31m.txt"
        terminal.out("${name.shellQuoted()}: OK\n")

        assertEquals("'evil'\$'\\033''[31m.txt': OK\n", terminal.out)
    }

    @Test
    fun `the colour line is styled for standard error`() {
        val terminal = RecordingTerminal(errAnsi = true)
        colour(terminal, "notes.txt")
        assertEquals("$ESC[31merror: $ESC[1mnotes.txt$ESC[0m$ESC[31m is missing$ESC[0m\n", terminal.err)
    }

    @Test
    fun `the styling examples do what the README says`() {
        val joined: Styled = red("a") + " b"
        assertEquals("a b", joined.toString())
        assertEquals(red("a") + " b", plain(red("a"), " b"))
        val list: Styled = listOf(red("a"), "b").joinToStyled(dim(" | "))
        assertEquals("$ESC[31ma$ESC[0m$ESC[2m | $ESC[0mb", list.render(ansi = true))
        assertEquals("a | b", listOf(red("a"), "b").joinToString(" | "))
        assertEquals("a $ESC[31mb$ESC[0m", plain("a ", red("b")).render(ansi = true))
        assertEquals(12, red("name").padEnd(12).length)
        assertEquals("$ESC[1;31mfailed$ESC[0m", (bold + red)("failed").render(ansi = true))
        assertEquals("a\n  ", red("a\n").padEnd(4).toString())
    }

    @Test
    fun `a colour option overrides both streams`() {
        assertTrue(terminalFor("always").ansi)
        assertTrue(terminalFor("always").errAnsi)
        assertFalse(terminalFor("never").ansi)
        assertFalse(terminalFor("never").errAnsi)
    }

    @Test
    fun `the policy functions take a lookup of your own`() {
        val myEnv = mapOf("COLUMNS" to "100")
        assertEquals(100, resolveColumns(myEnv::get))
        assertTrue(ansiEnabled(isTty = true, env = myEnv::get))
    }

    @Test
    fun `a border is plain on the Linux console`() {
        assertEquals("+--+", borderFor(RecordingTerminal(isLinuxConsole = true)))
        assertEquals("╭──╮", borderFor(RecordingTerminal()))
    }

    @Test
    fun `layout wraps only for a terminal`() {
        assertEquals(100, layoutWidth(RecordingTerminal(columns = 100, outIsTerminal = true)))
        assertEquals(0, layoutWidth(RecordingTerminal(columns = 100)))
    }

    @Test
    fun `main exits zero after writes that landed`() {
        val terminal = RecordingTerminal()
        var exited: Int? = null

        mainExitingWith(terminal) { exited = it }

        assertEquals("done\n", terminal.out)
        assertEquals(0, exited)
    }

    @Test
    fun `main exits with the broken pipe code for a closed pipe`() {
        val terminal = RecordingTerminal()
        terminal.failWith(WriteError.BrokenPipe(Stream.Out))
        var exited: Int? = null

        mainExitingWith(terminal) { exited = it }

        assertEquals(BROKEN_PIPE_EXIT, exited)
    }

    @Test
    fun `finish exits zero after writes that landed`() = runTest {
        assertEquals(0, finish(RecordingTerminal()))
    }

    @Test
    fun `finish exits with the broken pipe code for a closed pipe`() = runTest {
        val terminal = RecordingTerminal()
        terminal.failWith(WriteError.BrokenPipe(Stream.Out))
        assertEquals(BROKEN_PIPE_EXIT, finish(terminal))
    }

    @Test
    fun `finish reports a failure it cannot name and exits one`() = runTest {
        val terminal = RecordingTerminal()
        terminal.failWith(WriteError.Unknown(Stream.Out, Exception("No space left on device")))

        assertEquals(1, finish(terminal))
        assertEquals("error: cannot write to standard output: No space left on device\n", terminal.err)
    }

    @Test
    fun `finish names the cause of a refused write in its own words`() = runTest {
        val terminal = RecordingTerminal()
        terminal.failWith(WriteError.Refused(Stream.Out, SystemCause.NoSpace, errno = 28))

        assertEquals(1, finish(terminal))
        assertEquals("error: cannot write to standard output: no space left on the device\n", terminal.err)
    }

    @Test
    fun `a cause the words do not name is shown with its errno`() {
        assertEquals("the system refused (InvalidInput, errno 22)", describe(SystemCause.InvalidInput, 22))
    }

    @Test
    fun `an export renders no table after standard output failed`() {
        val terminal = RecordingTerminal()
        val rendered = mutableListOf<String>()

        export(terminal, listOf("a", "b", "c")) { table ->
            rendered += table
            if (table == "a") terminal.failWith(WriteError.BrokenPipe(Stream.Out))
            "$table\n"
        }

        assertEquals(listOf("a"), rendered)
        assertEquals("", terminal.out)
        assertEquals(BROKEN_PIPE_EXIT, exitCode(terminal, terminal.writeResult()))
    }

    @Test
    fun `an export goes on when only standard error failed`() {
        val terminal = RecordingTerminal()
        terminal.failWith(WriteError.Refused(Stream.Err, SystemCause.NoSpace, errno = 28))

        export(terminal, listOf("a", "b")) { table -> "$table\n" }

        assertEquals("a\nb\n", terminal.out)
    }

    @Test
    fun `printing a long output writes every line and exits zero`() {
        val terminal = RecordingTerminal()
        var exited: Int? = null

        streamingMainExitingWith(terminal, (1..10_000).asSequence().map { "line $it\n" }) { exited = it }

        assertEquals(10_000, terminal.out.count { it == '\n' })
        assertEquals(0, exited)
    }

    @Test
    fun `printing a long output stops after the write that failed`() {
        val terminal = RecordingTerminal()
        var taken = 0
        val lines = (1..10_000_000).asSequence().map { number ->
            taken = number
            if (number == 5_000) terminal.failWith(WriteError.BrokenPipe(Stream.Out))
            "line $number\n"
        }
        var exited: Int? = null

        streamingMainExitingWith(terminal, lines) { exited = it }

        assertEquals(BROKEN_PIPE_EXIT, exited)
        // The first write's lines 1 to 6,664 fill a chunk of 64 K characters, and line 6,665 did not fit in it.
        assertEquals(6_665, taken)
    }

    @Test
    fun `the errors a test fails a terminal with are reported per stream`() {
        val terminal = failingTerminal()

        assertEquals(Err(WriteError.BrokenPipe(Stream.Out)), terminal.writeResult(Stream.Out))
        assertEquals(Err(WriteError.Refused(Stream.Err, SystemCause.NoSpace, 28)), terminal.writeResult(Stream.Err))
        assertEquals(null, WriteError.Unknown(Stream.Out).cause)
    }

    @Test
    fun `a hand written terminal takes the safe defaults`() = runTest {
        val recorder = Recorder()
        recorder.out("x")

        assertEquals("x", recorder.written.toString())
        assertEquals(0, recorder.columns)
        assertFalse(
            recorder.ansi || recorder.errAnsi || recorder.outIsTerminal || recorder.errIsTerminal ||
                recorder.inIsTerminal || recorder.isLinuxConsole,
        )
        assertContentEquals(ByteArray(0), recorder.readIn().assertSuccess())
        assertEquals(0, finish(recorder))
    }

    @Test
    fun `reading a piped config gives its text`() {
        val piped = readingTerminals().piped

        assertEquals("name = \"kern\"\n", readConfig(piped))
        assertEquals("", piped.err)
    }

    @Test
    fun `reading a config at a terminal asks for a pipe instead of waiting`() {
        val terminal = RecordingTerminal(inIsTerminal = true, input = "typed".encodeToByteArray())

        assertNull(readConfig(terminal))
        assertEquals("error: pipe the config in, as in: app < config.txt\n", terminal.err)
    }

    @Test
    fun `reading a config that fails says why`() {
        val broken = readingTerminals().broken

        assertNull(readConfig(broken))
        assertEquals("error: cannot read standard input: it is a directory\n", broken.err)
    }

    @Test
    fun `reading a config past the limit names the limit`() {
        val terminal = RecordingTerminal(input = ByteArray(1_048_577))

        assertNull(readConfig(terminal))
        assertEquals("error: cannot read standard input: it holds more than 1048576 bytes\n", terminal.err)
    }

    @Test
    fun `the first line of the input is printed and the rest is left`() {
        val terminal = RecordingTerminal(input = "y\r\ny\ny\n".encodeToByteArray())

        assertEquals(0, firstLine(terminal))
        assertEquals("y\n", terminal.out)
        assertContentEquals("y\ny\n".encodeToByteArray(), terminal.readIn().assertSuccess())
    }

    @Test
    fun `an empty input prints no line`() {
        val terminal = RecordingTerminal()

        assertEquals(0, firstLine(terminal))
        assertEquals("", terminal.out)
    }

    @Test
    fun `a failed read of the first line says why`() {
        val broken = readingTerminals().broken

        assertEquals(1, firstLine(broken))
        assertEquals("error: cannot read standard input: it is a directory\n", broken.err)
    }

    @Test
    fun `NUL records are printed one name a line with what is not text escaped`() {
        val names = byteArrayOf(0x61, 0x0A, 0x62, 0, 0x63, 0xE9.toByte(), 0)
        val terminal = RecordingTerminal(input = names)

        assertEquals(0, listNames(terminal))
        assertEquals("a\\nb\nc\\xE9\n", terminal.out)
    }

    @Test
    fun `NUL records go back out sorted byte for byte each with its NUL`() {
        val names = byteArrayOf(0x62, 0xE9.toByte(), 0, 0x61, 0x0A, 0x62, 0)
        val terminal = RecordingTerminal(input = names)

        assertEquals(0, sortNames(terminal))
        assertContentEquals(byteArrayOf(0x61, 0x0A, 0x62, 0, 0x62, 0xE9.toByte(), 0), terminal.outBytes)
    }

    @Test
    fun `NUL records with their separator are copied byte for byte the last without a NUL when it had none`() {
        val names = byteArrayOf(0x61, 0x0A, 0, 0x62, 0xE9.toByte())
        val terminal = RecordingTerminal(input = names)

        assertEquals(0, firstNames(terminal))
        assertContentEquals(names, terminal.outBytes)
    }

    @Test
    fun `NUL records with their separator stop after ten`() {
        val ten = (0..9).joinToString("") { "$it\u0000" }
        val terminal = RecordingTerminal(input = "${ten}eleventh".encodeToByteArray())

        assertEquals(0, firstNames(terminal))
        assertEquals(ten, terminal.out)
    }

    @Test
    fun `a NUL record past the limit says why`() {
        val terminal = RecordingTerminal(input = ByteArray(4097) { 0x61 })

        assertEquals(1, listNames(terminal))
        assertEquals("error: cannot read standard input: it holds more than 4096 bytes\n", terminal.err)
    }
}
