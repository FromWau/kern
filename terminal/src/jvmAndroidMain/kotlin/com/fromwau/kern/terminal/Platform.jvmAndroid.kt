@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.terminal

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.net.SocketTimeoutException
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.getOrSet

/**
 * Shared JVM/Android stdio; the platform actual supplies the probes for a terminal, which is all that differs per
 * platform. The JVM's one probe, [isTty], covers standard input too, and it has none for standard error. Standard input
 * is System.in, so a program that replaced it through System.setIn reads its replacement.
 */
internal fun jvmPlatformIo(
    isTty: () -> Boolean,
    inIsTty: () -> Boolean = isTty,
    errIsTty: () -> Boolean = { false },
    outSink: OutputStream = FileOutputStream(FileDescriptor.out),
    errSink: OutputStream = FileOutputStream(FileDescriptor.err),
    inSource: InputStream = System.`in`,
): PlatformIo {
    // A sink per terminal rather than System.out/System.err: a failure recorded on a process-wide stream
    // would decide every later terminal's answer too.
    val out = StreamSink(outSink, Stream.Out)
    val err = StreamSink(errSink, Stream.Err)
    return PlatformIo(
        writeOut = out::write,
        writeErr = err::write,
        isTty = lazy(isTty)::value,
        errIsTty = lazy(errIsTty)::value,
        // No ioctl without JNI, so the COLUMNS env var handled by resolveColumns is the only width source.
        width = { null },
        ansiCapable = { true },
        failureOf = { if (it == Stream.Out) out.failure else err.failure },
        inIsTty = lazy(inIsTty)::value,
        readInChunk = { buffer -> readChunk(inSource, buffer) },
    )
}

private fun readChunk(source: InputStream, buffer: ByteArray): Result<Int, ReadError> = try {
    Ok(source.read(buffer).coerceAtLeast(0))
} catch (e: IOException) {
    e.rethrowIfInterrupt()
    // The JDK raises a directory and a failing device alike as a plain IOException, with no errno to tell them apart.
    Err(ReadError.Unknown(e))
}

/**
 * Throws this on when it reports that the thread was interrupted, with the thread's interrupt flag set again, which
 * the stream may have cleared. An interrupt is the thread's owner asking it to stop, not a failure of the stream: as a
 * typed error it would end the stream for good. A socket's read timeout shares the type but is a failure.
 */
private fun IOException.rethrowIfInterrupt() {
    if (this !is InterruptedIOException || this is SocketTimeoutException) return
    Thread.currentThread().interrupt()
    throw this
}

/** Writes bytes to [sink] at once, keeps the first failure a PrintStream would swallow, and writes nothing after it. */
internal class StreamSink(
    private val sink: OutputStream,
    private val stream: Stream,
) {
    private val firstFailure = AtomicReference<WriteError?>(null)

    val failure: WriteError? get() = firstFailure.load()

    @Synchronized
    fun write(bytes: ByteArray) {
        if (firstFailure.load() != null) return
        try {
            sink.write(bytes)
            sink.flush()
        } catch (e: IOException) {
            e.rethrowIfInterrupt()
            // The JDK raises every failed write as a plain IOException, with no errno to tell a closed pipe
            // from a full disk.
            firstFailure.store(WriteError.Unknown(stream, e))
        }
    }
}

private val queues = ThreadLocal<AfterWritesQueue>()

internal actual fun afterWritesQueue(): AfterWritesQueue = queues.getOrSet(::AfterWritesQueue)
