@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.terminal

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Result
import com.fromwau.kern.text.decodeUtf8
import com.fromwau.kern.text.wellFormed
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

// Rust's console writes stop at 64 Ki UTF-16 units a call too, so one call never needs an unbounded buffer.
internal const val WIDE_WRITE_CHUNK = 64 * 1024

/**
 * Writes [text] to [stream] as UTF-16, as a Windows console takes it: through [writeChars], which writes `count` chars
 * of `chars` from `from` and answers how many it took, at most [WIDE_WRITE_CHUNK] a call and never half a surrogate
 * pair. An unpaired surrogate goes out as U+FFFD, as it does in UTF-8. Null when all of it went out; otherwise the
 * first refusal, or a write of zero when a call took nothing and refused nothing.
 */
internal fun writeWide(
    text: String,
    stream: Stream,
    writeChars: (chars: CharArray, from: Int, count: Int) -> Result<Int, WriteError>,
): WriteError? {
    val chars = text.wellFormed().toCharArray()
    var written = 0
    while (written < chars.size) {
        var count = minOf(WIDE_WRITE_CHUNK, chars.size - written)
        if (written + count < chars.size && chars[written + count - 1].isHighSurrogate()) count--
        when (val write = writeChars(chars, written, count)) {
            is Result.Success if write.value == 0 -> return WriteError.Refused(stream, SystemCause.WriteZero, null)
            is Result.Success -> written += write.value
            is Result.Error -> return write.error
        }
    }
    return null
}

/**
 * Writes bytes to [stream] as [writeWide] does, each write's bytes read as UTF-8 on their own and each part that is no
 * UTF-8 as U+FFFD, keeps the first failure, and writes nothing after it.
 */
internal class WideOutput(
    private val stream: Stream,
    private val writeChars: (chars: CharArray, from: Int, count: Int) -> Result<Int, WriteError>,
) {
    private val firstFailure = AtomicReference<WriteError?>(null)

    val failure: WriteError? get() = firstFailure.load()

    fun write(bytes: ByteArray) {
        if (firstFailure.load() != null) return
        val failed = writeWide(bytes.decodeUtf8(), stream, writeChars) ?: return
        val _ = firstFailure.compareAndSet(null, failed)
    }
}

/** The error of a console write to [stream] that failed with the Win32 error [lastError], 0 when it left none. */
internal fun consoleWriteErrorOf(stream: Stream, lastError: UInt): WriteError = writeErrorOf(
    stream,
    SystemCause.ofWindowsError(lastError),
    lastError.takeIf { it != 0u }?.toInt(),
    closedPipe = false,
)
