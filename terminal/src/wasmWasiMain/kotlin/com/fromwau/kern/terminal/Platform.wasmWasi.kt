@file:OptIn(ExperimentalWasmInterop::class, UnsafeWasmMemoryApi::class)

package com.fromwau.kern.terminal

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.text.encodeUtf8
import kotlin.wasm.ExperimentalWasmInterop
import kotlin.wasm.WasmImport
import kotlin.wasm.unsafe.MemoryAllocator
import kotlin.wasm.unsafe.Pointer
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.withScopedMemoryAllocator

/**
 * Standard input, output and error through WASI's file descriptors 0, 1 and 2. WASI has no way to ask for the width.
 */
internal actual fun platformIo(): PlatformIo {
    val out = WasiStream(STDOUT, Stream.Out)
    val err = WasiStream(STDERR, Stream.Err)
    return PlatformIo(
        writeOut = out::write,
        writeErr = err::write,
        isTty = { isTerminal(STDOUT) },
        errIsTty = { isTerminal(STDERR) },
        width = { null },
        ansiCapable = { true },
        failureOf = { if (it == Stream.Out) out.failure else err.failure },
        inIsTty = { isTerminal(STDIN) },
        readInChunk = { buffer -> readChunk(STDIN, buffer) },
    )
}

/** Reads the next bytes of [fd] into [buffer]: how many, 0 at its end, or why the host refused. */
internal fun readChunk(fd: Int, buffer: ByteArray): Result<Int, ReadError> = withScopedMemoryAllocator { allocator ->
    val memory = allocator.allocate(buffer.size)
    val iovec = allocator.allocate(8)
    val read = allocator.allocate(4)
    iovec.storeInt(memory.address.toInt())
    (iovec + 4).storeInt(buffer.size)
    var errno: Int
    do {
        errno = fdRead(fd, iovec.address.toInt(), 1, read.address.toInt())
    } while (errno == Errno.EINTR.wasi)
    if (errno != SUCCESS) return@withScopedMemoryAllocator Err(readErrorOf(Errno.hereOrNull(errno), errno))
    val count = read.loadInt()
    for (index in 0 until count) buffer[index] = (memory + index).loadByte()
    Ok(count)
}

/**
 * Writes to [fd] at once, keeps the first write the host refused, and writes nothing after it. [fdWriteCall] stands in
 * for WASI's `fd_write` in tests.
 */
internal class WasiStream(
    private val fd: Int,
    private val stream: Stream,
    private val fdWriteCall: FdWrite = { file, iovs, length, written -> fdWrite(file, iovs, length, written) },
) {
    var failure: WriteError? = null
        private set

    fun write(text: String) {
        if (failure != null) return
        val errno = writeAll(fd, text.encodeUtf8(), fdWriteCall)
        failure = when (errno) {
            SUCCESS -> null
            WROTE_NONE -> WriteError.Refused(stream, SystemCause.WriteZero, null)
            else -> writeErrorOf(stream, SystemCause.ofErrno(errno), errno, closedPipe = errno == Errno.EPIPE.wasi)
        }
    }
}

/**
 * Writes every byte of [bytes] with [fdWriteCall], however many calls the host takes, asking again after an
 * interrupted one and, when the host answered EAGAIN, after [fd] could take more or a 1 ms sleep. Returns the WASI
 * errno, 0 on success, or [WROTE_NONE] when a call took none of them.
 */
private fun writeAll(
    fd: Int,
    bytes: ByteArray,
    fdWriteCall: FdWrite,
): Int = withScopedMemoryAllocator { allocator ->
    val buffer = allocator.copyOf(bytes)
    val iovec = allocator.allocate(8)
    val written = allocator.allocate(4)
    var offset = 0
    while (offset < bytes.size) {
        iovec.storeInt((buffer + offset).address.toInt())
        (iovec + 4).storeInt(bytes.size - offset)
        val errno = fdWriteCall(fd, iovec.address.toInt(), 1, written.address.toInt())
        // Interrupted before it took any byte, so asking again loses nothing.
        if (errno == Errno.EINTR.wasi) continue
        // Under Node a standard stream may be a non-blocking pipe, which answers EAGAIN while its reader lags behind.
        if (errno == Errno.EAGAIN.wasi) {
            waitUntilWritable(fd)
            continue
        }
        if (errno != SUCCESS) return@withScopedMemoryAllocator errno
        // Asked again, it would take nothing again, forever.
        if (written.loadInt() == 0) return@withScopedMemoryAllocator WROTE_NONE
        offset += written.loadInt()
    }
    SUCCESS
}

/**
 * Waits until the host says [fd] can take more bytes, or its reader went, which the next write reports. When the host
 * cannot say, or answers with an error (Node's answer for a reader that went, on Linux), it sleeps a millisecond
 * instead, so the caller asks again without spinning.
 */
private fun waitUntilWritable(fd: Int) {
    val waited = pollOne { subscription ->
        (subscription + 8).storeByte(EventType.FdWrite.tag)
        (subscription + 16).storeInt(fd)
    }
    if (waited) return
    val _ = pollOne { subscription ->
        (subscription + 8).storeByte(EventType.Clock.tag)
        (subscription + 16).storeInt(CLOCKID_MONOTONIC)
        (subscription + 24).storeLong(ONE_MILLISECOND_IN_NANOSECONDS)
    }
}

/** Calls `poll_oneoff` with the one subscription [describe] writes; whether it answered one event, without error. */
private fun pollOne(describe: (subscription: Pointer) -> Unit): Boolean = withScopedMemoryAllocator { allocator ->
    val subscription = allocator.allocate(SUBSCRIPTION_SIZE)
    val event = allocator.allocate(EVENT_SIZE)
    val eventCount = allocator.allocate(4)
    for (index in 0 until SUBSCRIPTION_SIZE) (subscription + index).storeByte(0)
    describe(subscription)
    pollOneoff(subscription.address.toInt(), event.address.toInt(), 1, eventCount.address.toInt()) == SUCCESS &&
        eventCount.loadInt() == 1 &&
        (event + 8).loadShort().toInt() == SUCCESS
}

// The test wasi-libc's isatty makes: a character device that can neither seek nor tell.
private fun isTerminal(fd: Int): Boolean = withScopedMemoryAllocator { allocator ->
    val stat = allocator.allocate(FDSTAT_SIZE)
    if (fdFdstatGet(fd, stat.address.toInt()) != SUCCESS) return@withScopedMemoryAllocator false
    val rightsBase = (stat + 8).loadLong()
    stat.loadByte() == FILETYPE_CHARACTER_DEVICE && rightsBase and (RIGHT_FD_SEEK or RIGHT_FD_TELL) == 0L
}

private fun MemoryAllocator.copyOf(bytes: ByteArray): Pointer {
    val pointer = allocate(bytes.size)
    bytes.forEachIndexed { index, byte -> (pointer + index).storeByte(byte) }
    return pointer
}

/** WASI's `fd_write`: writes the [iovs] buffers to [fd], stores the byte count at [written], and returns the errno. */
internal typealias FdWrite = (fd: Int, iovs: Int, iovsLength: Int, written: Int) -> Int

@WasmImport("wasi_snapshot_preview1", "fd_write")
private external fun fdWrite(fd: Int, iovs: Int, iovsLength: Int, written: Int): Int

@WasmImport("wasi_snapshot_preview1", "poll_oneoff")
private external fun pollOneoff(subscriptions: Int, events: Int, count: Int, eventCount: Int): Int

@WasmImport("wasi_snapshot_preview1", "fd_read")
private external fun fdRead(fd: Int, iovs: Int, iovsLength: Int, read: Int): Int

@WasmImport("wasi_snapshot_preview1", "fd_fdstat_get")
private external fun fdFdstatGet(fd: Int, stat: Int): Int

private const val STDIN = 0
private const val STDOUT = 1
private const val STDERR = 2
private const val SUCCESS = 0

// No WASI errno is negative.
private const val WROTE_NONE = -1
private const val FDSTAT_SIZE = 24
private const val FILETYPE_CHARACTER_DEVICE: Byte = 2
private const val RIGHT_FD_SEEK = 1L shl 2
private const val RIGHT_FD_TELL = 1L shl 5

// The layouts of poll_oneoff's subscription and event, in wasi_snapshot_preview1's typenames.witx.
private const val SUBSCRIPTION_SIZE = 48
private const val EVENT_SIZE = 32

/** What a `poll_oneoff` subscription waits for, by the [tag] WASI gives it. */
private enum class EventType(val tag: Byte) {
    Clock(0),
    FdWrite(2),
}

private const val CLOCKID_MONOTONIC = 1
private const val ONE_MILLISECOND_IN_NANOSECONDS = 1_000_000L

private val queue = AfterWritesQueue()

internal actual fun afterWritesQueue(): AfterWritesQueue = queue
