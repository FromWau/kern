package com.fromwau.kern.terminal

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertError
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun io(
    out: (ByteArray) -> Unit = {},
    err: (ByteArray) -> Unit = {},
    isTty: Boolean = false,
    errIsTty: Boolean = false,
    width: Int? = null,
    ansiCapable: Boolean = true,
    errAnsiCapable: Boolean = ansiCapable,
    env: Map<String, String> = emptyMap(),
    failureOf: (Stream) -> WriteError? = { null },
    afterPendingWrites: (() -> Unit) -> Unit = { it() },
    inIsTty: Boolean = false,
    readInChunk: (ByteArray) -> Result<Int, ReadError> = { Ok(0) },
) = PlatformIo(
    writeOut = out,
    writeErr = err,
    isTty = { isTty },
    errIsTty = { errIsTty },
    width = { width },
    ansiCapable = { ansiCapable },
    errAnsiCapable = { errAnsiCapable },
    env = { env[it] },
    failureOf = failureOf,
    afterPendingWrites = afterPendingWrites,
    inIsTty = { inIsTty },
    readInChunk = readInChunk,
)

/** A platform whose every probe counts its calls, keyed by the probe's name. */
private class CountingProbes {
    val calls = mutableMapOf<String, Int>()

    private fun <T> probe(name: String, answer: T): () -> T = {
        calls[name] = (calls[name] ?: 0) + 1
        answer
    }

    val io = PlatformIo(
        writeOut = {},
        writeErr = {},
        isTty = probe("isTty", true),
        errIsTty = probe("errIsTty", true),
        width = probe("width", 120),
        ansiCapable = probe("ansiCapable", true),
        errAnsiCapable = probe("errAnsiCapable", true),
        env = { null },
        inIsTty = probe("inIsTty", true),
    )
}

/**
 * Assembly, not policy: that every platform's answers reach the right knob. The precedence ladders
 * themselves are pinned by TerminalPolicyTest.
 */
class PlatformIoTest {

    @Test
    fun `making a terminal probes nothing`() {
        val probes = CountingProbes()

        val _ = probes.io.toTerminal()

        assertEquals(emptyMap(), probes.calls)
    }

    @Test
    fun `the first read probes what it needs once and a second read probes nothing`() {
        val probes = CountingProbes()
        val terminal = probes.io.toTerminal()

        repeat(2) { assertEquals(120, terminal.columns) }
        assertEquals(mapOf("width" to 1), probes.calls)

        repeat(2) { assertTrue(terminal.ansi) }
        repeat(2) { assertTrue(terminal.outIsTerminal) }
        assertEquals(mapOf("width" to 1, "isTty" to 1, "ansiCapable" to 1), probes.calls)

        repeat(2) { assertTrue(terminal.errAnsi) }
        repeat(2) { assertTrue(terminal.errIsTerminal) }
        repeat(2) { assertTrue(terminal.inIsTerminal) }
        val each = listOf("width", "isTty", "ansiCapable", "errIsTty", "errAnsiCapable", "inIsTty")
        assertEquals(each.associateWith { 1 }, probes.calls)
    }

    @Test
    fun `out and err go to their own sinks`() {
        val out = StringBuilder()
        val err = StringBuilder()
        val terminal = io(
            out = { out.append(it.decodeToString()) },
            err = { err.append(it.decodeToString()) },
        ).toTerminal()

        terminal.out("to-out")
        terminal.err("to-err")

        assertEquals("to-out", out.toString())
        assertEquals("to-err", err.toString())
    }

    @Test
    fun `text bytes and names reach one sink in order with text as UTF-8 and bytes unchanged`() {
        val out = mutableListOf<String>()
        val terminal = io(
            out = { bytes -> out += bytes.joinToString(" ") { (it.toInt() and 0xFF).toString(16) } },
        ).toTerminal()

        terminal.out("é")
        terminal.out(byteArrayOf(0xE9.toByte(), 0))
        terminal.out(OsString("a"))

        assertEquals(listOf("c3 a9", "e9 0", "61"), out)
    }

    @Test
    fun `standard error decides its own colour`() {
        val redirectedErr = io(isTty = true, errIsTty = false).toTerminal()
        assertTrue(redirectedErr.ansi)
        assertFalse(redirectedErr.errAnsi)

        assertTrue(io(isTty = false, errIsTty = true).toTerminal().errAnsi)
        assertTrue(io(env = mapOf("FORCE_COLOR" to "1")).toTerminal().errAnsi)
    }

    @Test
    fun `each stream says whether it is a terminal from the probe that decides its colour`() {
        val errRedirected = io(isTty = true, errIsTty = false).toTerminal()
        assertTrue(errRedirected.outIsTerminal)
        assertFalse(errRedirected.errIsTerminal)

        val outRedirected = io(isTty = false, errIsTty = true).toTerminal()
        assertFalse(outRedirected.outIsTerminal)
        assertTrue(outRedirected.errIsTerminal)
    }

    @Test
    fun `standard input says whether it is a terminal from its own probe`() {
        assertTrue(io(inIsTty = true).toTerminal().inIsTerminal)
        assertFalse(io(isTty = true, errIsTty = true, inIsTty = false).toTerminal().inIsTerminal)
    }

    @Test
    fun `the Linux console is told from a terminal emulator by TERM`() {
        for (term in listOf("linux", "linux-16color")) {
            assertTrue(io(env = mapOf("TERM" to term)).toTerminal().isLinuxConsole, term)
        }
        for (term in listOf("xterm-256color", "xterm-kitty", "screen.linux", "linuxlike", "dumb", "")) {
            assertFalse(io(env = mapOf("TERM" to term)).toTerminal().isLinuxConsole, term)
        }
        assertFalse(io(env = emptyMap()).toTerminal().isLinuxConsole)
    }

    @Test
    fun `standard input is read from the platform reads`() {
        val terminal = io(readInChunk = { Err(ReadError.Unavailable) }).toTerminal()

        terminal.readIn().assertError<ReadError.Unavailable>()
    }

    @Test
    fun `the lines of standard input are read from the platform reads`() {
        val terminal = io(readInChunk = { Err(ReadError.Unavailable) }).toTerminal()

        assertEquals(listOf(Err(ReadError.Unavailable)), terminal.readInLines().toList())
    }

    @Test
    fun `the detected width is used but COLUMNS still wins`() {
        assertEquals(120, io(width = 120).toTerminal().columns)
        assertEquals(40, io(width = 120, env = mapOf("COLUMNS" to "40")).toTerminal().columns)
    }

    @Test
    fun `an undetectable width falls back to eighty`() {
        // The JVM and Android answer null here on every run, so this is their normal path, not an edge case.
        assertEquals(80, io(width = null).toTerminal().columns)
    }

    @Test
    fun `a handle that cannot render colour gates it unless colour is forced`() {
        assertFalse(io(isTty = true, ansiCapable = false).toTerminal().ansi)
        assertTrue(io(isTty = false, ansiCapable = false, env = mapOf("FORCE_COLOR" to "1")).toTerminal().ansi)
    }

    @Test
    fun `the handle of each stream decides whether that stream can render colour`() {
        val outRedirected = io(isTty = true, errIsTty = true, ansiCapable = false, errAnsiCapable = true).toTerminal()
        assertFalse(outRedirected.ansi)
        assertTrue(outRedirected.errAnsi)

        val errRedirected = io(isTty = true, errIsTty = true, ansiCapable = true, errAnsiCapable = false).toTerminal()
        assertTrue(errRedirected.ansi)
        assertFalse(errRedirected.errAnsi)
    }

    @Test
    fun `a write failure reaches the terminal as its typed error`() {
        assertEquals(Ok(Unit), io().toTerminal().writeResult())
        assertEquals(
            Err(WriteError.BrokenPipe(Stream.Out)),
            io(failureOf = { WriteError.BrokenPipe(it) }).toTerminal().writeResult(),
        )
    }

    @Test
    fun `each stream reports its own failure`() {
        val failures = mapOf(
            Stream.Out to WriteError.BrokenPipe(Stream.Out),
            Stream.Err to WriteError.Refused(Stream.Err, SystemCause.NoSpace, 28),
        )
        val both = io(failureOf = { failures[it] }).toTerminal()
        val errOnly = io(failureOf = { if (it == Stream.Err) failures[it] else null }).toTerminal()

        assertEquals(Err(failures.getValue(Stream.Out)), both.writeResult(Stream.Out))
        assertEquals(Err(failures.getValue(Stream.Err)), both.writeResult(Stream.Err))
        assertEquals(Ok(Unit), errOnly.writeResult(Stream.Out))
        assertEquals(Err(failures.getValue(Stream.Err)), errOnly.writeResult(Stream.Err))
    }

    @Test
    fun `awaiting the write result waits for the platform and then answers`() = runTest {
        var failure: WriteError? = null
        val terminal = io(
            failureOf = { failure },
            afterPendingWrites = { landed ->
                failure = WriteError.Unknown(Stream.Out)
                landed()
            },
        ).toTerminal()

        assertEquals(Ok(Unit), terminal.writeResult())
        assertEquals(Err(WriteError.Unknown(Stream.Out)), terminal.awaitWriteResult())
    }

    @Test
    fun `the block after writes waits for the platform and gets the answer it has then`() {
        var failure: WriteError? = null
        var landed: () -> Unit = {}
        val terminal = io(failureOf = { failure }, afterPendingWrites = { landed = it }).toTerminal()
        var answer: EmptyResult<WriteError>? = null

        terminal.afterWrites { answer = it }
        assertNull(answer)

        failure = WriteError.Unknown(Stream.Out)
        landed()
        assertEquals(Err(WriteError.Unknown(Stream.Out)), answer)
    }
}
