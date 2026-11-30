package com.fromwau.kern.terminal

import com.fromwau.kern.result.Result
import com.fromwau.kern.text.ChunkedLines
import com.fromwau.kern.text.InternalKernApi
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock

/**
 * Standard input, read through one buffer: what [lines] read past the line it handed out stays for the next read of
 * either kind, so nothing is lost between them. [readChunk] reads the system's next bytes: how many, 0 at the end.
 */
@InternalKernApi
public class StandardInput(readChunk: (buffer: ByteArray) -> Result<Int, ReadError>) {
    private val lock = reentrantLock()
    private val input = ChunkedLines(READ_CHUNK_BYTES, readChunk, ReadError::TooLarge)

    /** [Terminal.readIn]: what is held, then the rest of the input. */
    public fun readAll(maxBytes: Long?): Result<ByteArray, ReadError> = lock.withLock {
        readAll(maxBytes, input::read)
    }

    /** [Terminal.readInLines]: each line as it is read, up to the end or the first error. */
    public fun lines(maxLineBytes: Int?): Sequence<Result<String, ReadError>> =
        input.lines(maxLineBytes) { next -> lock.withLock(next) }
}
