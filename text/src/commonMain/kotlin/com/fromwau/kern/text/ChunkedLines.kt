package com.fromwau.kern.text

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError

/**
 * An input read in chunks through one buffer, as lines or as raw bytes: what [lines] read past the line it handed
 * out stays for the next read of either kind, so nothing is lost between them. Use it from one thread at a time.
 *
 * @param chunkBytes how many bytes one [readChunk] for [lines] asks for.
 * @param readChunk reads the input's next bytes into the buffer it is given: how many, 0 at the end.
 * @param tooLong the error for a line longer than its limit: the limit, and at least how many bytes it holds.
 * @param held where the bytes read past a line wait; a test passes one that holds fewer.
 */
@InternalKernApi
public class ChunkedLines<E : ResultError>(
    chunkBytes: Int,
    private val readChunk: (buffer: ByteArray) -> Result<Int, E>,
    private val tooLong: (limitBytes: Long, atLeastBytes: Long) -> E,
    private val held: Lines = Lines(),
) {
    // Made on the first line read, so an input only ever read as raw bytes holds none.
    private val buffer by lazy(LazyThreadSafetyMode.NONE) { ByteArray(chunkBytes) }

    /** Up to `into.size` bytes, those held first: how many, 0 at the end. */
    public fun read(into: ByteArray): Result<Int, E> = if (held.isEmpty) readChunk(into) else Ok(held.take(into))

    /**
     * Each line as it is read, up to the end or the first error, which is the last item. Each step runs inside
     * [around], which may answer it without reading, such as to refuse an input closed meanwhile.
     */
    public fun lines(
        maxLineBytes: Int?,
        around: (next: () -> Result<String, E>?) -> Result<String, E>? = { it() },
    ): Sequence<Result<String, E>> = sequence {
        while (true) {
            val line = around { nextLine(maxLineBytes) } ?: break
            yield(line)
            if (line is Result.Error) break
        }
    }

    /** The next line, reading as much as it takes; null at the end of the input. */
    private fun nextLine(maxLineBytes: Int?): Result<String, E>? {
        while (true) {
            when (val next = held.next(maxLineBytes)) {
                is NextLine.Line -> return Ok(next.text)
                is NextLine.TooLong -> return next.asError()
                NextLine.Incomplete -> {}
            }
            val count = when (val read = readChunk(buffer)) {
                is Result.Success -> read.value
                is Result.Error -> return read
            }
            if (count == 0) {
                return when (val last = held.finish(maxLineBytes)) {
                    is NextLine.Line -> Ok(last.text)
                    is NextLine.TooLong -> last.asError()
                    NextLine.Incomplete, null -> null
                }
            }
            if (!held.add(buffer, count)) {
                return Err(tooLong(held.mostBytes.toLong(), held.heldBytes.toLong() + count))
            }
        }
    }

    private fun NextLine.TooLong.asError() = Err(tooLong(limitBytes.toLong(), atLeastBytes))
}
