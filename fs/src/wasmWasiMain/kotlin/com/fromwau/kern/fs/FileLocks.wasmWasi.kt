@file:OptIn(UnsafeWasmMemoryApi::class, ExperimentalWasmInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.path.Path
import com.fromwau.kern.text.encodeUtf8
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlin.wasm.ExperimentalWasmInterop
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.withScopedMemoryAllocator

// Preview1 has no call to lock a file, and the gate refuses every lock before this is reached.
internal actual fun tryOsLock(
    lockFile: Path,
    target: WriteTarget,
    permissions: Int?,
    newMode: Int,
): OsLock = OsLock.Failed(NativeUnavailableFailure(NativeUnavailable.Wasi))

public actual fun currentProcessIdOrNull(): Long? = null

// Preview1 has no process ids, so no pid file can name a process still running.
internal actual fun isProcessRunning(pid: Long): Boolean = false

// Node's timer can wake a little before the time asked, so the wait goes on until the monotonic clock says it is up.
internal actual fun sleepMillis(millis: Long): Boolean {
    val wakeAt = TimeSource.Monotonic.markNow() + millis.milliseconds
    while (wakeAt.hasNotPassedNow()) {
        if (!pollClock(-wakeAt.elapsedNow())) return false
    }
    return true
}

/** Waits [timeout] by `poll_oneoff` on one relative monotonic clock; false when the call failed. */
private fun pollClock(timeout: Duration): Boolean = withScopedMemoryAllocator { allocator ->
    val subscription = allocator.allocate(SUBSCRIPTION_SIZE)
    for (offset in 0 until SUBSCRIPTION_SIZE) (subscription + offset).storeByte(0)
    (subscription + 8).storeByte(EventType.CLOCK.tag)
    (subscription + 16).storeInt(ClockId.MONOTONIC.id)
    (subscription + 24).storeLong(timeout.inWholeNanoseconds.coerceAtLeast(1))
    val event = allocator.allocate(EVENT_SIZE)
    val events = allocator.allocate(Int.SIZE_BYTES)
    pollOneoff(subscription.address.toInt(), event.address.toInt(), 1, events.address.toInt()) == SUCCESS
}

// A write that fails is dropped: standard error is where kern reports what it has nowhere else to report.
internal actual fun printToStandardError(text: String) {
    val bytes = "$text\n".encodeUtf8()
    withScopedMemoryAllocator { allocator ->
        val buffer = allocator.allocate(bytes.size)
        bytes.forEachIndexed { index, byte -> (buffer + index).storeByte(byte) }
        val iovec = allocator.allocate(IOVEC_SIZE)
        val written = allocator.allocate(Int.SIZE_BYTES)
        var sent = 0
        while (sent < bytes.size) {
            iovec.storeInt(buffer.address.toInt() + sent)
            (iovec + 4).storeInt(bytes.size - sent)
            if (fdWrite(STANDARD_ERROR, iovec.address.toInt(), 1, written.address.toInt()) != SUCCESS) return
            val count = written.loadInt()
            if (count <= 0) return
            sent += count
        }
    }
}

private const val STANDARD_ERROR = 2

// A preview1 `subscription` and `event`, as poll_oneoff takes and fills them.
private const val SUBSCRIPTION_SIZE = 48
private const val EVENT_SIZE = 32
