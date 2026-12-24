@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.terminal

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.js.ExperimentalWasmJsInterop
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Runs under Node, where the test task's output is captured rather than a terminal. */
class PlatformNodeTest {

    @Test
    fun `writes to both streams land`() {
        val terminal = defaultTerminal()
        terminal.out("kern terminal test: standard output\n")
        terminal.err("kern terminal test: standard error\n")
        assertEquals(Ok(Unit), terminal.writeResult())
    }

    @Test
    fun `captured output is not a terminal`() {
        val io = platformIo()
        assertEquals(false, io.isTty())
        assertEquals(false, io.errIsTty())
    }

    @Test
    fun `a stream Node marks as a TTY is a terminal`() {
        setStdoutIsTty(true)
        try {
            assertEquals(true, platformIo().isTty())
            assertEquals(true, defaultTerminal().outIsTerminal)
        } finally {
            setStdoutIsTty(false)
        }
    }

    @Test
    fun `a closed pipe Node reports is a broken pipe on that stream alone`() {
        val terminal = defaultTerminal()
        emitStdoutError("EPIPE")
        try {
            assertEquals(Err(WriteError.BrokenPipe(Stream.Out)), terminal.writeResult(Stream.Out))
            assertEquals(Ok(Unit), terminal.writeResult(Stream.Err))
        } finally {
            forgetStdoutError()
        }
    }

    @Test
    fun `a pipe whose reader has gone is a broken pipe at once without yielding to Node`() {
        // Windows has no FIFO to open without blocking.
        if (isWindows()) return
        pointStdoutAt(pipeWithoutReader(), queued = false)
        try {
            val terminal = defaultTerminal()
            terminal.out("lost\n")

            assertEquals(Err(WriteError.BrokenPipe(Stream.Out)), terminal.writeResult(Stream.Out))
            assertEquals(0, stdoutChunksWritten())
        } finally {
            restoreStdoutStream()
            removePipe()
        }
    }

    @Test
    fun `a full pipe holds the writer until another process has read all of it`() = runTest {
        if (isWindows()) return@runTest
        pointStdoutAt(pipeReadByAnotherProcess(), queued = false)
        try {
            val text = "kern äöü €\n".repeat(100_000)
            val terminal = defaultTerminal()
            terminal.out(text)

            assertEquals(Ok(Unit), terminal.writeResult(Stream.Out))
            assertEquals(0, stdoutChunksWritten())
            val copied = suspendCoroutine { read -> endPipeAndAwaitWhatWasRead { read.resume(it) } }
            assertEquals(text.length, copied.length)
            assertTrue(copied == text, "the copy differs from the text written")
        } finally {
            restoreStdoutStream()
            removePipe()
        }
    }

    @Test
    fun `text after text the stream still holds is written through the stream to keep the order`() {
        if (isWindows()) return
        pointStdoutAt(pipeWithoutReader(), queued = true)
        try {
            val terminal = defaultTerminal()
            terminal.out("in order\n")

            assertEquals(Ok(Unit), terminal.writeResult(Stream.Out))
            assertEquals(1, stdoutChunksWritten())
        } finally {
            restoreStdoutStream()
            removePipe()
        }
    }

    @Test
    fun `a stream with no descriptor of its own as in a worker thread is written through the stream`() {
        pointStdoutAt(NO_DESCRIPTOR, queued = false)
        try {
            val terminal = defaultTerminal()
            terminal.out("through the stream\n")

            assertEquals(Ok(Unit), terminal.writeResult(Stream.Out))
            assertEquals(1, stdoutChunksWritten())
        } finally {
            restoreStdoutStream()
        }
    }

    @Test
    fun `a failure Node reports after the write returns is awaited as Refused with its cause`() = runTest {
        val terminal = defaultTerminal()
        failStdoutWritesLater("ENOSPC", -28)
        try {
            terminal.out("lost\n")

            assertEquals(Ok(Unit), terminal.writeResult())
            assertEquals(
                Err(WriteError.Refused(Stream.Out, SystemCause.NoSpace, 28)),
                terminal.awaitWriteResult(),
            )
        } finally {
            restoreStdoutWrite()
            forgetStdoutError()
        }
    }

    @Test
    fun `the block after writes waits for Node to answer the writes before it`() = runTest {
        val terminal = defaultTerminal()
        failStdoutWritesLater("EIO", -5)
        try {
            terminal.out("lost\n")

            val answer = suspendCoroutine { answered -> terminal.afterWrites { answered.resume(it) } }

            assertEquals(Err(WriteError.Refused(Stream.Out, SystemCause.InputOutput, 5)), answer)
        } finally {
            restoreStdoutWrite()
            forgetStdoutError()
        }
    }

    @Test
    fun `a closed pipe Node reports after the write returns is awaited as a broken pipe`() = runTest {
        val terminal = defaultTerminal()
        failStdoutWritesLater("EPIPE", -32)
        try {
            terminal.out("lost\n")

            assertEquals(Err(WriteError.BrokenPipe(Stream.Out)), terminal.awaitWriteResult())
            assertEquals(Ok(Unit), terminal.writeResult(Stream.Err))
        } finally {
            restoreStdoutWrite()
            forgetStdoutError()
        }
    }

    @Test
    fun `a throw with no error number from the write that waits for the others is Unknown`() = runTest {
        val terminal = defaultTerminal()
        throwOnEmptyStdoutWrite("write after end")
        try {
            terminal.out("landed\n")

            assertEquals(Err(WriteError.Unknown(Stream.Out)), terminal.awaitWriteResult())
        } finally {
            restoreStdoutWrite()
            forgetStdoutError()
        }
    }

    @Test
    fun `a throw from the block after writes is thrown on once rather than taken for a failed write`() {
        val terminal = defaultTerminal()
        answerWritesAtOnce()
        var runs = 0
        try {
            val failure = assertFailsWith<IllegalStateException> {
                terminal.afterWrites {
                    runs++
                    error("bug in the block")
                }
            }

            assertEquals("bug in the block", failure.message)
            assertEquals(1, runs)
            assertEquals(Ok(Unit), terminal.writeResult())
        } finally {
            restoreWrites()
            forgetStdoutError()
            forgetStderrError()
        }
    }

    @Test
    fun `under Node the code after a call runs before its block and a call from a block waits for Node`() = runTest {
        val terminal = defaultTerminal()
        val events = mutableListOf<String>()

        suspendCoroutine { finished ->
            terminal.afterWrites {
                events += "outer starts"
                terminal.afterWrites {
                    events += "inner"
                    finished.resume(Unit)
                }
                events += "outer ends"
            }
            events += "outermost call returned"
        }

        assertEquals(listOf("outermost call returned", "outer starts", "outer ends", "inner"), events)
    }

    @Test
    fun `each chunk of a long output waits for Node to answer the one before it`() = runTest {
        val terminal = defaultTerminal()
        answerStdoutWritesLater()
        try {
            val chunk = "x".repeat(65_536)

            val written = suspendCoroutine { finished ->
                terminal.outEach(sequenceOf(chunk, chunk, chunk)) { finished.resume(it) }
            }

            assertEquals(Ok(Unit), written)
            assertEquals(3, stdoutChunksWritten())
            assertEquals(false, stdoutChunkWrittenEarly())
        } finally {
            restoreStdoutWrite()
        }
    }

    @Test
    fun `the environment is read from the host`() {
        assertNotNull(platformIo().env("PATH"))
    }

    @Test
    fun `a file read as standard input comes through byte for byte`() {
        val bytes = byteArrayOf(
            0xEF.toByte(),
            0xBB.toByte(),
            0xBF.toByte(),
            'a'.code.toByte(),
            0x0D,
            0x0A,
            0xFF.toByte(),
        )
        val fd = openTempFileHolding(bytes.joinToString("") { (it.toInt() and 0xFF).toChar().toString() })
        try {
            assertContentEquals(bytes, readAll(maxBytes = null) { nodeReadChunk(fd, it) }.assertSuccess())
        } finally {
            closeAndRemoveTempFile(fd)
        }
    }

    @Test
    fun `a closed descriptor read as standard input is Unavailable`() {
        val fd = openTempDirectory()
        closeFd(fd)

        readAll(maxBytes = null) { nodeReadChunk(fd, it) }.assertError<ReadError.Unavailable>()
    }

    @Test
    fun `a non-blocking standard input with nothing yet is Refused for WouldBlock`() {
        // Windows has no FIFO to open without blocking.
        if (isWindows()) return
        val fd = openQuietNonBlockingPipe()
        try {
            val refused = readAll(maxBytes = null) { nodeReadChunk(fd, it) }.assertError<ReadError.Refused>()
            assertEquals(ReadError.Refused(SystemCause.WouldBlock, eagain()), refused)
        } finally {
            closeQuietPipe()
        }
    }

    @Test
    fun `a directory read as standard input is IsADirectory`() {
        val fd = openTempDirectory()
        try {
            readAll(maxBytes = null) { nodeReadChunk(fd, it) }.assertError<ReadError.IsADirectory>()
        } finally {
            closeFd(fd)
        }
    }
}

// The text's characters are written as Latin-1, one byte each, so it can hold any byte.
private fun openTempFileHolding(latin1: String): Int = js(
    """(() => {
        const fs = process.getBuiltinModule('fs');
        const path = process.getBuiltinModule('path').join(
            process.getBuiltinModule('os').tmpdir(), 'kern-terminal-stdin-' + process.pid + '-' + Date.now());
        fs.writeFileSync(path, Buffer.from(latin1, 'latin1'));
        const fd = fs.openSync(path, 'r');
        globalThis.kernTempPaths = globalThis.kernTempPaths || {};
        globalThis.kernTempPaths[fd] = path;
        return fd;
    })()""",
)

private fun closeAndRemoveTempFile(fd: Int): Unit = js(
    "{ const fs = process.getBuiltinModule('fs'); fs.closeSync(fd); fs.rmSync(globalThis.kernTempPaths[fd]); }",
)

private fun openTempDirectory(): Int =
    js("process.getBuiltinModule('fs').openSync(process.getBuiltinModule('os').tmpdir(), 'r')")

private fun closeFd(fd: Int): Unit = js("process.getBuiltinModule('fs').closeSync(fd)")

private fun isWindows(): Boolean = js("process.platform === 'win32'")

private fun eagain(): Int = js("process.getBuiltinModule('os').constants.errno.EAGAIN")

// The read end of a FIFO opened without blocking, with a writer open that writes nothing, so a read finds no input
// and no end either.
private fun openQuietNonBlockingPipe(): Int = js(
    """(() => {
        const fs = process.getBuiltinModule('fs');
        const fifo = process.getBuiltinModule('path').join(
            process.getBuiltinModule('os').tmpdir(), 'kern-terminal-fifo-' + process.pid + '-' + Date.now());
        process.getBuiltinModule('child_process').execFileSync('mkfifo', [fifo]);
        const reader = fs.openSync(fifo, fs.constants.O_RDONLY | fs.constants.O_NONBLOCK);
        const writer = fs.openSync(fifo, fs.constants.O_WRONLY | fs.constants.O_NONBLOCK);
        globalThis.kernQuietPipe = { fifo, reader, writer };
        return reader;
    })()""",
)

private fun closeQuietPipe(): Unit = js(
    """{
        const fs = process.getBuiltinModule('fs');
        const pipe = globalThis.kernQuietPipe;
        fs.closeSync(pipe.reader);
        fs.closeSync(pipe.writer);
        fs.rmSync(pipe.fifo);
    }""",
)

// The write end of a pipe whose only reader has closed, so every write to it fails with EPIPE.
private fun pipeWithoutReader(): Int = js(
    """(() => {
        const fs = process.getBuiltinModule('fs');
        const fifo = process.getBuiltinModule('path').join(
            process.getBuiltinModule('os').tmpdir(), 'kern-terminal-gone-' + process.pid + '-' + Date.now());
        process.getBuiltinModule('child_process').execFileSync('mkfifo', [fifo]);
        const reader = fs.openSync(fifo, fs.constants.O_RDONLY | fs.constants.O_NONBLOCK);
        const writer = fs.openSync(fifo, fs.constants.O_WRONLY | fs.constants.O_NONBLOCK);
        fs.closeSync(reader);
        globalThis.kernPipe = { fifo, writer, reader: -1 };
        return writer;
    })()""",
)

// The write end of a pipe that a cat in another process copies to a file, so a write larger than the pipe holds
// must wait for it to read.
private fun pipeReadByAnotherProcess(): Int = js(
    """(() => {
        const fs = process.getBuiltinModule('fs');
        const base = process.getBuiltinModule('path').join(
            process.getBuiltinModule('os').tmpdir(), 'kern-terminal-read-' + process.pid + '-' + Date.now());
        const pipe = { fifo: base + '.fifo', copy: base + '.txt', writer: -1, reader: -1 };
        process.getBuiltinModule('child_process').execFileSync('mkfifo', [pipe.fifo]);
        globalThis.kernPipe = pipe;
        pipe.reader = fs.openSync(pipe.fifo, fs.constants.O_RDONLY | fs.constants.O_NONBLOCK);
        pipe.writer = fs.openSync(pipe.fifo, fs.constants.O_WRONLY | fs.constants.O_NONBLOCK);
        const out = fs.openSync(pipe.copy, 'w');
        try {
            pipe.cat = process.getBuiltinModule('child_process')
                .spawn('cat', [pipe.fifo], { stdio: ['ignore', out, 'inherit'] });
        } finally {
            fs.closeSync(out);
        }
        return pipe.writer;
    })()""",
)

// Closes the pipe's write end, so the cat reaches its end, and hands [read] what it copied once it has exited.
private fun endPipeAndAwaitWhatWasRead(read: (String) -> Unit): Unit = js(
    """{
        const fs = process.getBuiltinModule('fs');
        const pipe = globalThis.kernPipe;
        fs.closeSync(pipe.writer);
        pipe.writer = -1;
        pipe.cat.on('exit', () => read(fs.readFileSync(pipe.copy, 'utf8')));
    }""",
)

private const val NO_DESCRIPTOR = -1

// Standard output as a stream on [fd], or on none when it is [NO_DESCRIPTOR], that is not a terminal, with text still
// held by the stream when [queued]. Its write counts the chunks written through the stream.
private fun pointStdoutAt(fd: Int, queued: Boolean): Unit = js(
    """{
        const s = process.stdout;
        s.kernRealFd = s.fd;
        s.fd = fd < 0 ? undefined : fd;
        s.isTTY = undefined;
        Object.defineProperty(s, 'writableLength', { value: queued ? 1 : 0, configurable: true });
        s.kernRealWrite = s.write;
        s.kernChunks = 0;
        s.write = function (chunk) {
            if (chunk.length > 0) s.kernChunks++;
            return true;
        };
    }""",
)

private fun restoreStdoutStream(): Unit = js(
    """{
        const s = process.stdout;
        s.write = s.kernRealWrite;
        delete s.writableLength;
        s.fd = s.kernRealFd;
    }""",
)

private fun removePipe(): Unit = js(
    """{
        const fs = process.getBuiltinModule('fs');
        const pipe = globalThis.kernPipe;
        if (pipe.writer >= 0) fs.closeSync(pipe.writer);
        if (pipe.reader >= 0) fs.closeSync(pipe.reader);
        if (pipe.cat) pipe.cat.kill();
        if (pipe.copy) fs.rmSync(pipe.copy, { force: true });
        fs.rmSync(pipe.fifo);
        delete globalThis.kernPipe;
    }""",
)

private fun setStdoutIsTty(value: Boolean): Unit = js("{ process.stdout.isTTY = value ? true : undefined; }")

// As Node does when the reader of a pipe has gone: an error event after the write returned.
private fun emitStdoutError(code: String): Unit =
    js("{ const e = new Error('write ' + code); e.code = code; process.stdout.emit('error', e); }")

// As Node does on a terminal it writes later, Windows' console: the write returns, and the failure, a system error with
// its errno name as code and libuv's negated number as errno, comes later, to the callback of every write still waiting
// and then as the stream's error event. Callbacks run in the order the writes were made. Only text fails, so an empty
// write learns of the failure only by waiting for the one before it. Nothing reaches the real standard output, and once
// restoreStdoutWrite puts the double away, its late callbacks do nothing, so a test that ends before them cannot leave
// a failure for the next one.
private fun failStdoutWritesLater(code: String, errno: Int): Unit = js(
    """{
        const s = process.stdout;
        s.kernRealWrite = s.write;
        s.isTTY = true;
        let failure = null;
        let previous = Promise.resolve();
        let putAway = false;
        s.kernPutDoubleAway = () => { putAway = true; };
        s.write = function (chunk, encoding, callback) {
            const done = typeof encoding === 'function' ? encoding : callback;
            previous = previous.then(() => new Promise(landed => setTimeout(landed, 10))).then(() => {
                if (putAway) return;
                if (chunk.length > 0 && failure == null) {
                    failure = new Error(code + ': write');
                    failure.code = code;
                    failure.errno = errno;
                    failure.syscall = 'write';
                    if (done) done(failure);
                    s.emit('error', failure);
                } else if (done) {
                    done(failure);
                }
            });
            return true;
        };
    }""",
)

// Like Node on a terminal it writes later, each write is answered later, in order; it notes a chunk written while an
// earlier write is unanswered.
private fun answerStdoutWritesLater(): Unit = js(
    """{
        const s = process.stdout;
        s.kernRealWrite = s.write;
        s.isTTY = true;
        let previous = Promise.resolve();
        let unanswered = 0;
        let putAway = false;
        s.kernChunks = 0;
        s.kernEarly = false;
        s.kernPutDoubleAway = () => { putAway = true; };
        s.write = function (chunk, encoding, callback) {
            const done = typeof encoding === 'function' ? encoding : callback;
            if (chunk.length > 0) {
                if (unanswered > 0) s.kernEarly = true;
                s.kernChunks++;
            }
            unanswered++;
            previous = previous.then(() => new Promise(answered => setTimeout(answered, 5))).then(() => {
                if (putAway) return;
                unanswered--;
                if (done) done(null);
            });
            return true;
        };
    }""",
)

private fun stdoutChunksWritten(): Int = js("process.stdout.kernChunks")

private fun stdoutChunkWrittenEarly(): Boolean = js("process.stdout.kernEarly")

// As a stream that throws on any write, here only on the empty one, so the text before it lands.
private fun throwOnEmptyStdoutWrite(message: String): Unit = js(
    """{
        const s = process.stdout;
        s.kernRealWrite = s.write;
        s.write = function (chunk) {
            if (chunk.length === 0) throw new Error(message);
            return true;
        };
    }""",
)

// As a stream that answers each write before the write returns, so the block after writes runs inside the write.
private fun answerWritesAtOnce(): Unit = js(
    """{
        [process.stdout, process.stderr].forEach(s => {
            s.kernRealWrite = s.write;
            s.write = function (chunk, encoding, callback) {
                const done = typeof encoding === 'function' ? encoding : callback;
                if (done) done(null);
                return true;
            };
        });
    }""",
)

private fun restoreWrites(): Unit = js(
    "{ [process.stdout, process.stderr].forEach(s => { s.write = s.kernRealWrite; }); }",
)

private fun forgetStderrError(): Unit = js("{ process.stderr[Symbol.for('kern.terminal.writeError')] = null; }")

private fun restoreStdoutWrite(): Unit = js(
    "{ const s = process.stdout; if (s.kernPutDoubleAway) s.kernPutDoubleAway(); delete s.kernPutDoubleAway; " +
        "s.write = s.kernRealWrite; s.isTTY = undefined; }",
)

private fun forgetStdoutError(): Unit = js("{ process.stdout[Symbol.for('kern.terminal.writeError')] = null; }")
