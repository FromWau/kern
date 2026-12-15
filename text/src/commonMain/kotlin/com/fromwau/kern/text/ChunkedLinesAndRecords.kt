package com.fromwau.kern.text

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError

/**
 * An input read in chunks through one buffer, as lines, records or raw bytes: what [lines] or [records] read past
 * the piece it handed out stays for the next read of any kind, so nothing is lost between them. Use it from one thread
 * at a time.
 *
 * @param chunkBytes how many bytes one [readChunk] for [lines] or [records] asks for.
 * @param readChunk reads the input's next bytes into the buffer it is given: how many, 0 at the end.
 * @param tooLong the error for a line or record longer than its limit: the limit, and at least how many bytes it holds.
 * @param held where the bytes read past a line or record wait, and how many it may hold.
 */
@InternalKernApi
public class ChunkedLinesAndRecords<E : ResultError>(
    chunkBytes: Int,
    private val readChunk: (buffer: ByteArray) -> Result<Int, E>,
    private val tooLong: (limitBytes: Long, atLeastBytes: Long) -> E,
    private val held: LinesAndRecords = LinesAndRecords(),
) {
    // Made on the first line or record read, so an input only ever read as raw bytes holds none.
    private val buffer by lazy(LazyThreadSafetyMode.NONE) { ByteArray(chunkBytes) }

    // The part of the last chunk read that [held] had no room for yet: buffer from pendingAt up to pendingEnd.
    private var pendingAt = 0
    private var pendingEnd = 0

    /** Up to `into.size` bytes, those held first: how many, 0 at the end. */
    public fun read(into: ByteArray): Result<Int, E> {
        if (!held.isEmpty) return Ok(held.take(into))
        if (pendingAt == pendingEnd) return readChunk(into)
        val count = minOf(into.size, pendingEnd - pendingAt)
        buffer.copyInto(into, 0, pendingAt, pendingAt + count)
        pendingAt += count
        return Ok(count)
    }

    /**
     * Each line as it is read, up to the end or the first error, which is the last item. Each step runs inside
     * [around], which may answer it without reading, such as to refuse an input closed meanwhile.
     */
    public fun lines(
        maxLineBytes: Int?,
        around: (next: () -> Result<String, E>?) -> Result<String, E>? = { it() },
    ): Sequence<Result<String, E>> = pieces(around) {
        nextPiece({ held.nextLine(maxLineBytes) }, { held.finishLine(maxLineBytes) })
    }

    /**
     * Each record as it is read, the bytes up to [separator] as they came, as Rust's `BufRead::split` gives them: the
     * separator is left out, a last record needs none, an empty input has none, and two separators in a row hold an
     * empty one. With [keepSeparator] each record ends with its separator, as Rust's `BufRead::read_until` reads it, so
     * the records joined are the input byte for byte: only a last record that had none comes without one. The end,
     * [around] and an error as for [lines]; a record longer than [maxRecordBytes], not counting its separator, is
     * [tooLong].
     */
    public fun records(
        separator: Byte,
        maxRecordBytes: Int?,
        keepSeparator: Boolean = false,
        around: (next: () -> Result<ByteArray, E>?) -> Result<ByteArray, E>? = { it() },
    ): Sequence<Result<ByteArray, E>> = pieces(around) {
        nextPiece(
            { held.nextRecord(separator, maxRecordBytes, keepSeparator) },
            { held.finishRecord(maxRecordBytes) },
        )
    }

    private fun <T> pieces(
        around: (next: () -> Result<T, E>?) -> Result<T, E>?,
        next: () -> Result<T, E>?,
    ): Sequence<Result<T, E>> = sequence {
        while (true) {
            val piece = around(next) ?: break
            yield(piece)
            if (piece is Result.Error) break
        }
    }

    /** The next line or record [split] finds, reading as much as it takes; [finish] at the end; null after that. */
    private inline fun <T> nextPiece(
        split: () -> Split<T>,
        finish: () -> Split<T>?,
    ): Result<T, E>? {
        while (true) {
            when (val next = split()) {
                is Split.Piece -> return Ok(next.value)
                is Split.TooLong -> return next.asError()
                Split.Incomplete -> {}
            }
            if (pendingAt == pendingEnd) {
                val count = when (val read = readChunk(buffer)) {
                    is Result.Success -> read.value
                    is Result.Error -> return read
                }
                if (count == 0) {
                    return when (val last = finish()) {
                        is Split.Piece -> Ok(last.value)
                        is Split.TooLong -> last.asError()
                        Split.Incomplete, null -> null
                    }
                }
                pendingAt = 0
                pendingEnd = count
            }
            // As much as there is room for, so a piece ending in it comes out before the rest of the chunk is held.
            val room = minOf(pendingEnd - pendingAt, held.mostBytes - held.heldBytes)
            if (room == 0) {
                return Err(tooLong(held.mostBytes.toLong(), held.heldBytes.toLong() + pendingEnd - pendingAt))
            }
            val piece = if (pendingAt == 0) buffer else buffer.copyOfRange(pendingAt, pendingAt + room)
            val _ = held.add(piece, room)
            pendingAt += room
        }
    }

    private fun Split.TooLong.asError() = Err(tooLong(limitBytes.toLong(), atLeastBytes))
}
