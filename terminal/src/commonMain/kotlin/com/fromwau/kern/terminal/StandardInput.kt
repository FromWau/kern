package com.fromwau.kern.terminal

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.text.InternalKernApi
import com.fromwau.kern.text.Lines
import com.fromwau.kern.text.NextLine
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock

/**
 * Standard input, read through one buffer: what [lines] read past the line it handed out stays for the next read of
 * either kind, so nothing is lost between them. [readChunk] reads the system's next bytes: how many, 0 at the end.
 */
@InternalKernApi
public class StandardInput(private val readChunk: (buffer: ByteArray) -> Result<Int, ReadError>) {
    private val lock = reentrantLock()
    private val held = Lines()
    private val buffer = ByteArray(READ_CHUNK_BYTES)

    /** [Terminal.readIn]: what is held, then the rest of the input. */
    public fun readAll(maxBytes: Long?): Result<ByteArray, ReadError> = lock.withLock {
        readAll(maxBytes) { target -> if (held.isEmpty) readChunk(target) else Ok(held.take(target)) }
    }

    /** [Terminal.readInLines]: each line as it is read, up to the end or the first error. */
    public fun lines(maxLineBytes: Int?): Sequence<Result<String, ReadError>> = sequence {
        while (true) {
            val line = lock.withLock { nextLine(maxLineBytes) } ?: break
            yield(line)
            if (line is Result.Error) break
        }
    }

    /** The next line, reading as much as it takes; null at the end of the input. */
    private fun nextLine(maxLineBytes: Int?): Result<String, ReadError>? {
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
                return Err(ReadError.TooLarge(held.mostBytes.toLong(), held.heldBytes.toLong() + count))
            }
        }
    }

    private fun NextLine.TooLong.asError() = Err(ReadError.TooLarge(limitBytes.toLong(), atLeastBytes))
}
