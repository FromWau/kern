@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.terminal

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.isNode
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.text.decodeUtf8
import kotlin.js.ExperimentalWasmJsInterop

/**
 * Node's process streams when running under Node, and the console in a browser, which is never a terminal. Under
 * Node a pipe or a file is written synchronously, so a closed pipe fails the write itself and a full one holds the
 * writer, as on every other platform. A stream's own failure comes as an `error` event after the write returns, which
 * would end the process unhandled, so it is kept instead and reported from the next write on.
 */
internal actual fun platformIo(): PlatformIo = if (isNode()) nodePlatformIo() else browserPlatformIo()

private fun nodePlatformIo(): PlatformIo {
    keepNodeStreamErrors()
    val out = NodeStream(Stream.Out)
    val err = NodeStream(Stream.Err)
    return PlatformIo(
        writeOut = out::write,
        writeErr = err::write,
        isTty = { nodeIsTty(stdout = true) },
        errIsTty = { nodeIsTty(stdout = false) },
        width = { nodeColumns().takeIf { it > 0 } },
        ansiCapable = { true },
        failureOf = { if (it == Stream.Out) out.failure else err.failure },
        afterPendingWrites = { landed -> afterNodeWrites(stdout = true) { afterNodeWrites(stdout = false, landed) } },
        inIsTty = { nodeIsATty(STDIN) },
        readInChunk = { buffer -> nodeReadChunk(STDIN, buffer) },
    )
}

private fun browserPlatformIo(): PlatformIo = PlatformIo(
    // Each console call ends a line of its own, so the newline that ends the text would leave a blank one.
    writeOut = { consoleLog(it.decodeUtf8().removeSuffix("\n")) },
    writeErr = { consoleError(it.decodeUtf8().removeSuffix("\n")) },
    isTty = { false },
    width = { null },
    ansiCapable = { false },
    readInChunk = { Err(ReadError.Unavailable) },
)

/** Writes to Node's stream at once, keeps the first failure, thrown or reported by Node, and writes nothing after. */
private class NodeStream(private val stream: Stream) {
    private var thrown: WriteError? = null

    val failure: WriteError?
        get() = thrown ?: reported()

    fun write(bytes: ByteArray) {
        if (failure != null) return
        if (!nodeWriteThrew(stdout = stream == Stream.Out, latin1 = bytes.toLatin1())) return
        thrown = failureKeptAt(THROWN_ERROR) ?: WriteError.Unknown(stream)
    }

    private fun reported(): WriteError? = failureKeptAt(WRITE_ERROR)

    private fun failureKeptAt(key: String): WriteError? {
        val holder = if (stream == Stream.Out) ErrorHolder.Stdout else ErrorHolder.Stderr
        val code = keptErrorCode(holder.index, key) ?: return null
        val errno = keptErrorErrno(holder.index, key)
        return writeErrorOf(stream, SystemCause.ofErrnoName(code), errno, closedPipe = code == "EPIPE")
    }
}

/** These bytes as the Latin-1 string that spells them, one character per byte, for `Buffer.from(_, 'latin1')`. */
private fun ByteArray.toLatin1(): String = CharArray(size) { (this[it].toInt() and 0xFF).toChar() }.concatToString()

/** Reads the next bytes of [fd] into [buffer] with Node's synchronous read: how many, 0 at its end, or why not. */
internal fun nodeReadChunk(fd: Int, buffer: ByteArray): Result<Int, ReadError> {
    val chunk = nodeReadLatin1(fd, buffer.size) ?: return Err(nodeReadError())
    for (index in chunk.indices) buffer[index] = chunk[index].code.toByte()
    return Ok(chunk.length)
}

// Latin-1 maps each byte to the character of the same code, so bytes cross between Kotlin and JS as one string,
// unchanged.
// A non-blocking descriptor with nothing yet answers EAGAIN, reported as on every other platform. Windows ends a pipe
// with the code EOF rather than a read of 0 bytes.
private fun nodeReadLatin1(fd: Int, size: Int): String? = js(
    """(() => {
        const key = Symbol.for('kern.terminal.readError');
        const fs = typeof process.getBuiltinModule === 'function' ? process.getBuiltinModule('fs') : require('fs');
        const buffer = Buffer.alloc(size);
        try {
            const count = fs.readSync(fd, buffer, 0, size, null);
            return buffer.toString('latin1', 0, count);
        } catch (e) {
            if (e && e.code === 'EOF') return '';
            globalThis[key] = e;
            return null;
        }
    })()""",
)

private fun nodeReadError(): ReadError = readErrorOf(
    keptErrorCode(ErrorHolder.Global.index, READ_ERROR)?.let(Errno::namedOrNull),
    keptErrorErrno(ErrorHolder.Global.index, READ_ERROR),
)

// Asked of the descriptor rather than process.stdin, whose first use turns standard input into a stream.
private fun nodeIsATty(fd: Int): Boolean = js(
    "(typeof process.getBuiltinModule === 'function' ? process.getBuiltinModule('tty') : require('tty')).isatty(fd)",
)

private fun nodeIsTty(stdout: Boolean): Boolean = js("(stdout ? process.stdout : process.stderr).isTTY === true")

private fun nodeColumns(): Int = js("process.stdout.columns || process.stderr.columns || 0")

// The stream writes a pipe on Linux and macOS later, so a writer that never yields would queue without end and never
// see the reader go. Anything but a terminal is written with writeSync instead, which fails at once, waiting out the
// EAGAIN of a full pipe the stream made non-blocking. The stream still writes while it holds earlier writes, to keep
// the order, and when it has no fd of its own, as in a worker thread.
/**
 * Writes the bytes [latin1] spells, one per character, to standard output or error, and whether the write threw,
 * keeping what it threw at [THROWN_ERROR].
 */
private fun nodeWriteThrew(stdout: Boolean, latin1: String): Boolean = js(
    """(() => {
        const s = stdout ? process.stdout : process.stderr;
        try {
            const bytes = Buffer.from(latin1, 'latin1');
            const fd = !s.isTTY && s.writableLength === 0 && typeof s.fd === 'number' ? s.fd : -1;
            if (fd < 0) {
                s.write(bytes);
                return false;
            }
            const fs = typeof process.getBuiltinModule === 'function' ? process.getBuiltinModule('fs') : require('fs');
            let pause = null;
            for (let at = 0; at < bytes.length;) {
                try {
                    at += fs.writeSync(fd, bytes, at, bytes.length - at);
                } catch (e) {
                    if (e == null || e.code !== 'EAGAIN') throw e;
                    pause = pause || new Int32Array(new SharedArrayBuffer(4));
                    Atomics.wait(pause, 0, 0, 1);
                }
            }
            return false;
        } catch (e) {
            s[Symbol.for('kern.terminal.thrownError')] = e;
            return true;
        }
    })()""",
)

// Process-wide, like the streams: one listener each, however many terminals are made, keeping the first error.
private fun keepNodeStreamErrors(): Unit = js(
    "[process.stdout, process.stderr].forEach(s => { const key = Symbol.for('kern.terminal.writeError'); " +
        "if (!(key in s)) { s[key] = null; s.on('error', e => { if (s[key] == null) s[key] = e; }); } })",
)

/** Where an error is kept: a failed read's on the global object, a failed write's on its stream. */
private enum class ErrorHolder(val index: Int) {
    Global(0),
    Stdout(1),
    Stderr(2),
}

/** The code of the error kept at [key] on the [ErrorHolder] numbered [holder], such as `EPIPE`; null while none. */
private fun keptErrorCode(holder: Int, key: String): String? = js(
    "(() => { const e = (holder === 0 ? globalThis : holder === 1 ? process.stdout : process.stderr)" +
        "[Symbol.for(key)]; return e == null ? null : String(e.code || ''); })()",
)

// A system error's errno is libuv's, negated: the system's own number on Linux and macOS. Node's own errors have none.
private fun keptErrorErrno(holder: Int, key: String): Int? = js(
    "(() => { const e = (holder === 0 ? globalThis : holder === 1 ? process.stdout : process.stderr)" +
        "[Symbol.for(key)]; " +
        "return e != null && typeof e.errno === 'number' && typeof e.code === 'string' ? -e.errno : null; })()",
)

// Node runs write callbacks in order, so an empty write's callback comes after every earlier write's, and it gets
// their failure before the stream's error event does. A stream may also answer, or throw, before the write returns;
// callback then runs once the write has, so what it throws is the caller's, never the stream's failure.
private fun afterNodeWrites(stdout: Boolean, callback: () -> Unit): Unit = js(
    "{ const s = stdout ? process.stdout : process.stderr; const key = Symbol.for('kern.terminal.writeError'); " +
        "let writing = true; let answered = false; " +
        "try { s.write('', e => { if (e != null && s[key] == null) s[key] = e; " +
        "if (writing) answered = true; else callback(); }); } " +
        "catch (e) { if (s[key] == null) s[key] = e; answered = true; } " +
        "writing = false; if (answered) callback(); }",
)

private fun consoleLog(text: String): Unit = js("console.log(text)")

private fun consoleError(text: String): Unit = js("console.error(text)")

private const val STDIN = 0
private const val READ_ERROR = "kern.terminal.readError"
private const val WRITE_ERROR = "kern.terminal.writeError"
private const val THROWN_ERROR = "kern.terminal.thrownError"

private val queue = AfterWritesQueue()

internal actual fun afterWritesQueue(): AfterWritesQueue = queue
