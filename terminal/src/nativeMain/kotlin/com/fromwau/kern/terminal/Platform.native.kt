@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.terminal

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.atomicfu.locks.ReentrantLock
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.EINTR
import platform.posix.FILE
import platform.posix.clearerr
import platform.posix.fflush
import platform.posix.fileno
import platform.posix.isatty
import platform.posix.posix_errno
import platform.posix.read
import platform.posix.stderr
import platform.posix.stdout
import platform.posix.write

/**
 * Stdio shared by every native target; width, each stream's ANSI capability and Windows' console sinks are the only
 * per-family answers. A closed pipe on POSIX ends the process with SIGPIPE before anything can ask, unless the program
 * ignores that signal; [PlatformIo.failureOf] reports what remains: a full disk, a closed or unwritable handle.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun nativePlatformIo(
    width: () -> Int?,
    ansiCapable: () -> Boolean,
    errAnsiCapable: () -> Boolean = ansiCapable,
    readInChunk: (buffer: ByteArray) -> Result<Int, ReadError> = { readChunk(STDIN, it) },
    out: ByteSink = StdioSink(stdout, Stream.Out),
    err: ByteSink = StdioSink(stderr, Stream.Err),
): PlatformIo = PlatformIo(
    writeOut = out::write,
    writeErr = err::write,
    isTty = { isatty(fileno(stdout)) != 0 },
    errIsTty = { isatty(fileno(stderr)) != 0 },
    width = width,
    ansiCapable = ansiCapable,
    errAnsiCapable = errAnsiCapable,
    failureOf = { if (it == Stream.Out) out.failure else err.failure },
    inIsTty = { isatty(STDIN) != 0 },
    readInChunk = readInChunk,
)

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
        return Err(readErrorOf(Errno.hereOrNull(errno), errno))
    }
}

/** Where a standard stream's bytes go: written at once, the first write the system refused kept, nothing after it. */
internal interface ByteSink {
    /** The first write the system refused; read by whichever thread asks failureOf, not only the one writing. */
    val failure: WriteError?

    fun write(bytes: ByteArray)
}

/** One per stream, held for each whole write, so what two threads write at once comes one after the other. */
private val streamLocks: Map<Stream, ReentrantLock> = Stream.entries.associateWith { reentrantLock() }

/**
 * A [ByteSink] writing bytes to [file] as they are, after what the program's own `printf` left in its buffer. They go
 * to the descriptor and not through [file]: a C call that writes holds the lock of [file] while the system blocks it,
 * and `exit` waits for that lock, so one full pipe that nobody reads would keep the program from ever ending.
 */
@OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)
internal class StdioSink(
    private val file: CPointer<FILE>?,
    private val stream: Stream,
) : ByteSink {
    private val lock = streamLocks.getValue(stream)

    private val firstFailure = AtomicReference<WriteError?>(null)

    override val failure: WriteError? get() = firstFailure.load()

    override fun write(bytes: ByteArray) {
        // Before the lock too: another sink of this stream may hold it for ever, stuck in a full pipe.
        if (firstFailure.load() != null) return
        lock.withLock { writeLocked(bytes) }
    }

    private fun writeLocked(bytes: ByteArray) {
        if (firstFailure.load() != null) return
        while (fflush(file) != 0) {
            if (!retriesAfter(posix_errno())) return
        }
        val fd = fileno(file)
        var written = 0
        while (written < bytes.size) {
            // size_t is 32 bits wide on the 32-bit Android targets and 64 on the rest; convert() bridges both.
            val count = bytes.usePinned { pinned ->
                write(fd, pinned.addressOf(written), (bytes.size - written).convert()).convert<Int>()
            }
            if (count < 0 && !retriesAfter(posix_errno())) return
            written += count.coerceAtLeast(0)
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
        firstFailure.store(
            writeErrorOf(stream, SystemCause.ofErrno(errno), errno, closedPipe = isClosedPipe(errno)),
        )
        return false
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
