package com.fromwau.kern.terminal

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.text.encodeUtf8
import kotlin.concurrent.Volatile
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.EBADF
import platform.posix.EINTR
import platform.posix.EISDIR
import platform.posix.FILE
import platform.posix.clearerr
import platform.posix.fflush
import platform.posix.fileno
import platform.posix.fwrite
import platform.posix.isatty
import platform.posix.posix_errno
import platform.posix.read
import platform.posix.stderr
import platform.posix.stdout

/**
 * Stdio shared by every native target; width and each stream's ANSI capability are the only per-family answers. A
 * closed pipe on POSIX ends the process with SIGPIPE before anything can ask, unless the program ignores that
 * signal; [PlatformIo.failureOf] reports what remains: a full disk, a closed or unwritable handle.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun nativePlatformIo(
    width: Int?,
    ansiCapable: Boolean,
    errAnsiCapable: Boolean = ansiCapable,
    readInChunk: (buffer: ByteArray) -> Result<Int, ReadError> = { readChunk(STDIN, it) },
): PlatformIo {
    val out = StdioSink(stdout, Stream.Out)
    val err = StdioSink(stderr, Stream.Err)
    return PlatformIo(
        writeOut = out::write,
        writeErr = err::write,
        isTty = isatty(fileno(stdout)) != 0,
        errIsTty = isatty(fileno(stderr)) != 0,
        width = width,
        ansiCapable = ansiCapable,
        errAnsiCapable = errAnsiCapable,
        failureOf = { if (it == Stream.Out) out.failure else err.failure },
        inIsTty = isatty(STDIN) != 0,
        readInChunk = readInChunk,
    )
}

internal const val STDIN = 0

/** Reads the next bytes of [fd] into [buffer]: how many, 0 at its end, or why the read failed. */
@OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)
internal fun readChunk(fd: Int, buffer: ByteArray): Result<Int, ReadError> {
    while (true) {
        val count = buffer.usePinned { pinned -> read(fd, pinned.addressOf(0), buffer.size.convert()) }.convert<Int>()
        if (count >= 0) return Ok(count)
        val errno = posix_errno()
        // A signal that arrived before any byte did; nothing was read, so asking again loses nothing.
        if (errno == EINTR) continue
        return Err(
            when (errno) {
                EISDIR -> ReadError.IsADirectory
                // Closed, or open only for writing: there is no standard input to read.
                EBADF -> ReadError.Unavailable
                else -> ReadError.Refused(SystemCause.ofErrno(errno), errno)
            },
        )
    }
}

/** Writes to [file] at once, keeps the first write the system refused, and writes nothing after it. */
@OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)
internal class StdioSink(
    private val file: CPointer<FILE>?,
    private val stream: Stream,
) {
    // Read by whichever thread asks failureOf, not only the one writing.
    @Volatile
    var failure: WriteError? = null
        private set

    fun write(text: String) {
        if (failure != null) return
        val bytes = text.encodeUtf8()
        var written = 0
        while (written < bytes.size) {
            // Written by length rather than as a C string, which would end the text at its first NUL. size_t is 32
            // bits wide on the 32-bit Android targets and 64 on the rest; convert() bridges both.
            written += bytes.usePinned { pinned ->
                fwrite(pinned.addressOf(written), 1.convert(), (bytes.size - written).convert(), file).convert<Int>()
            }
            if (written < bytes.size && !retriesAfter(posix_errno())) return
        }
        // Flushed per write: text left in the buffer would fail only at exit, after the exit code was chosen.
        while (fflush(file) != 0) {
            if (!retriesAfter(posix_errno())) return
        }
    }

    /**
     * Whether the call that just failed with [errno] is worth repeating: a signal interrupted it before any byte went
     * out, and the stream's error flag is cleared for the next call. Otherwise records the failure.
     */
    private fun retriesAfter(errno: Int): Boolean {
        if (errno == EINTR) {
            clearerr(file)
            return true
        }
        failure = errorOf(errno)
        return false
    }

    private fun errorOf(errno: Int): WriteError = if (isClosedPipe(errno)) {
        WriteError.BrokenPipe(stream)
    } else {
        WriteError.Refused(stream, SystemCause.ofErrno(errno), errno)
    }
}

/**
 * Whether the write that just failed with [errno] went to a pipe whose reader is gone. Ask it before any other C
 * runtime call: on Windows it reads `_doserrno`, which the next one may overwrite.
 */
internal expect fun isClosedPipe(errno: Int): Boolean

@kotlin.native.concurrent.ThreadLocal
private val queue = AfterWritesQueue()

internal actual fun afterWritesQueue(): AfterWritesQueue = queue
