@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.terminal.Stream
import com.fromwau.kern.terminal.Terminal
import com.fromwau.kern.terminal.defaultTerminal
import com.fromwau.kern.terminal.err
import com.fromwau.kern.terminal.out
import com.fromwau.kern.terminal.withAnsi
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/** One per stream, held for each whole line, so lines that several sinks write to one stream never interleave. */
private val streamLocks: Map<Stream, Lock> = Stream.entries.associateWith { Lock() }

/**
 * Writes each entry as a line to [stream] of a terminal of its own, with the styles of its [format] when [color] allows
 * them.
 * A [LogFormat.JSON] line is never coloured, so it stays one parseable object per line. A terminal keeps a stream's
 * first failed write and writes nothing after it, so [close] puts a new one from [newTerminal] in its place, and the
 * next entry after a close is written again. Every console writer of a stream takes that stream's one lock per line.
 */
internal class ConsoleWriter(
    private val stream: Stream,
    private val format: LogFormat,
    private val color: ColorMode,
    private val newTerminal: () -> Terminal = ::defaultTerminal,
) : EntryWriter {
    private val render = styledRenderer(format)

    // Made on the first write after construction or a close; a close never runs during a write.
    private val opened = AtomicReference<Opened?>(null)

    override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> {
        (val terminal, val inColorMode) = opened.load() ?: open().also { opened.store(it) }
        val line = consoleLine(render(entry, config.timestamp))
        val failure = streamLocks.getValue(stream).withLock {
            if (stream == Stream.Out) inColorMode.out(line) else inColorMode.err(line)
            terminal.writeResult(stream).errorOrNull()
        }
        return if (failure != null) Err(SinkError.Dropped(failure)) else Ok(Unit)
    }

    override fun close(): EmptyResult<SinkError> {
        opened.store(null)
        return Ok(Unit)
    }

    private fun open(): Opened {
        val terminal = newTerminal()
        val colours = terminal.withAnsi(
            out = color.colors(terminal.ansi),
            err = color.colors(terminal.errAnsi),
        )
        return Opened(terminal, colours)
    }

    /** A [terminal], and the same terminal colouring as [color] says, which is what lines are written through. */
    private data class Opened(
        val terminal: Terminal,
        val inColorMode: Terminal,
    )
}

/** The [PlatformSink] writer where the program's own terminal is the platform's log: coloured text on stdout. */
internal fun terminalWriter(): EntryWriter = ConsoleWriter(Stream.Out, LogFormat.TEXT, ColorMode.AUTO)

internal actual fun writeToStandardError(text: String) {
    streamLocks.getValue(Stream.Err).withLock { defaultTerminal().err("$text\n") }
}
