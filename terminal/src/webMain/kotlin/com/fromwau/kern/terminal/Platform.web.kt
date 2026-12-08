@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.terminal

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.isNode
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import kotlin.js.ExperimentalWasmJsInterop

/**
 * Node's process streams when running under Node, and the console in a browser, which is never a terminal. Node
 * reports a broken pipe as an `error` event after the write returns, which would end the process unhandled; it is
 * kept instead and reported from the next write on.
 */
internal actual fun platformIo(): PlatformIo = if (isNode()) nodePlatformIo() else browserPlatformIo()

private fun nodePlatformIo(): PlatformIo {
    keepNodeStreamErrors()
    val out = NodeStream(Stream.Out)
    val err = NodeStream(Stream.Err)
    return PlatformIo(
        writeOut = out::write,
        writeErr = err::write,
        isTty = nodeIsTty(stdout = true),
        errIsTty = nodeIsTty(stdout = false),
        width = nodeColumns().takeIf { it > 0 },
        ansiCapable = true,
        failureOf = { if (it == Stream.Out) out.failure else err.failure },
        afterPendingWrites = { landed -> afterNodeWrites(stdout = true) { afterNodeWrites(stdout = false, landed) } },
        inIsTty = nodeIsATty(STDIN),
        readInChunk = { buffer -> nodeReadChunk(STDIN, buffer) },
    )
}

private fun browserPlatformIo(): PlatformIo = PlatformIo(
    // Each console call ends a line of its own, so the newline that ends the text would leave a blank one.
    writeOut = { consoleLog(it.removeSuffix("\n")) },
    writeErr = { consoleError(it.removeSuffix("\n")) },
    isTty = false,
    width = null,
    ansiCapable = false,
    readInChunk = { Err(ReadError.Unavailable) },
)

/** Writes to Node's stream at once, keeps the first failure, thrown or reported by Node, and writes nothing after. */
private class NodeStream(private val stream: Stream) {
    private var thrown: WriteError? = null

    val failure: WriteError?
        get() = thrown ?: reported()

    fun write(text: String) {
        if (failure != null) return
        if (!nodeWriteThrew(stdout = stream == Stream.Out, text = text)) return
        thrown = failureKeptAt(THROWN_ERROR) ?: WriteError.Unknown(stream)
    }

    private fun reported(): WriteError? = failureKeptAt(WRITE_ERROR)

    private fun failureKeptAt(key: String): WriteError? {
        val stdout = stream == Stream.Out
        val code = nodeStreamErrorCode(stdout, key) ?: return null
        val errno = nodeStreamErrorErrno(stdout, key)
        return when {
            code == "EPIPE" -> WriteError.BrokenPipe(stream)
            errno != null -> WriteError.Refused(stream, SystemCause.ofErrnoName(code), errno)
            else -> WriteError.Unknown(stream)
        }
    }
}

/** Reads the next bytes of [fd] into [buffer] with Node's synchronous read: how many, 0 at its end, or why not. */
internal fun nodeReadChunk(fd: Int, buffer: ByteArray): Result<Int, ReadError> {
    val chunk = nodeReadLatin1(fd, buffer.size) ?: return Err(nodeReadError())
    for (index in chunk.indices) buffer[index] = chunk[index].code.toByte()
    return Ok(chunk.length)
}

// Latin-1 maps each byte to the character of the same code, so the bytes cross into Kotlin as one string, unchanged.
// A descriptor Node made non-blocking answers EAGAIN while the writer is quiet, so the read sleeps 10 ms and asks
// again rather than spin. Windows ends a pipe with the code EOF rather than a read of 0 bytes.
private fun nodeReadLatin1(fd: Int, size: Int): String? = js(
    """(() => {
        const key = Symbol.for('kern.terminal.readError');
        const fs = typeof process.getBuiltinModule === 'function' ? process.getBuiltinModule('fs') : require('fs');
        const buffer = Buffer.alloc(size);
        for (;;) {
            try {
                const count = fs.readSync(fd, buffer, 0, size, null);
                return buffer.toString('latin1', 0, count);
            } catch (e) {
                if (e && e.code === 'EAGAIN') {
                    Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, 10);
                    continue;
                }
                if (e && e.code === 'EOF') return '';
                globalThis[key] = e;
                return null;
            }
        }
    })()""",
)

private fun nodeReadError(): ReadError {
    val code = nodeReadErrorCode()
    val errno = nodeReadErrorErrno()
    return when {
        code == "EISDIR" -> ReadError.IsADirectory
        // Closed, or open only for writing: there is no standard input to read.
        code == "EBADF" -> ReadError.Unavailable
        code != null && errno != null -> ReadError.Refused(SystemCause.ofErrnoName(code), errno)
        else -> ReadError.Unknown()
    }
}

private fun nodeReadErrorCode(): String? = js(
    "(() => { const e = globalThis[Symbol.for('kern.terminal.readError')]; " +
        "return e == null ? null : String(e.code || ''); })()",
)

// A system error's errno is libuv's, negated: the system's own number on Linux and macOS. Node's own errors have none.
private fun nodeReadErrorErrno(): Int? = js(
    "(() => { const e = globalThis[Symbol.for('kern.terminal.readError')]; " +
        "return e != null && typeof e.errno === 'number' && typeof e.code === 'string' ? -e.errno : null; })()",
)

// Asked of the descriptor rather than process.stdin, whose first use turns standard input into a stream.
private fun nodeIsATty(fd: Int): Boolean = js(
    "(typeof process.getBuiltinModule === 'function' ? process.getBuiltinModule('tty') : require('tty')).isatty(fd)",
)

private fun nodeIsTty(stdout: Boolean): Boolean = js("(stdout ? process.stdout : process.stderr).isTTY === true")

private fun nodeColumns(): Int = js("process.stdout.columns || process.stderr.columns || 0")

/** Writes [text] to standard output or error, and whether the write threw, keeping what it threw at [THROWN_ERROR]. */
private fun nodeWriteThrew(stdout: Boolean, text: String): Boolean = js(
    "(() => { const s = stdout ? process.stdout : process.stderr; try { s.write(text); return false; } " +
        "catch (e) { s[Symbol.for('kern.terminal.thrownError')] = e; return true; } })()",
)

// Process-wide, like the streams: one listener each, however many terminals are made, keeping the first error.
private fun keepNodeStreamErrors(): Unit = js(
    "[process.stdout, process.stderr].forEach(s => { const key = Symbol.for('kern.terminal.writeError'); " +
        "if (!(key in s)) { s[key] = null; s.on('error', e => { if (s[key] == null) s[key] = e; }); } })",
)

/** The code of the error kept at [key] on standard output or error, such as `EPIPE`; null while there is none. */
private fun nodeStreamErrorCode(stdout: Boolean, key: String): String? = js(
    "(() => { const e = (stdout ? process.stdout : process.stderr)[Symbol.for(key)]; " +
        "return e == null ? null : String(e.code || ''); })()",
)

/** The errno of the system error kept at [key], negated as [nodeReadErrorErrno] reads it; null for Node's own. */
private fun nodeStreamErrorErrno(stdout: Boolean, key: String): Int? = js(
    "(() => { const e = (stdout ? process.stdout : process.stderr)[Symbol.for(key)]; " +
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
private const val WRITE_ERROR = "kern.terminal.writeError"
private const val THROWN_ERROR = "kern.terminal.thrownError"

private val queue = AfterWritesQueue()

internal actual fun afterWritesQueue(): AfterWritesQueue = queue
