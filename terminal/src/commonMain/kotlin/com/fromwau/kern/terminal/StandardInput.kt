package com.fromwau.kern.terminal

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.fromSystemBytes
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.map
import com.fromwau.kern.text.ChunkedLinesAndRecords
import com.fromwau.kern.text.InternalKernApi
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock

/**
 * Standard input, read through one [ChunkedLinesAndRecords] under a lock, so [readAll], [lines] and the records share
 * what was read ahead and calls from several threads take turns. [readChunk] reads the system's next bytes: how many,
 * 0 at the end.
 */
@InternalKernApi
public class StandardInput(readChunk: (buffer: ByteArray) -> Result<Int, ReadError>) {
    private val lock = reentrantLock()
    private val input = ChunkedLinesAndRecords(READ_CHUNK_BYTES, readChunk, ReadError::TooLarge)

    /** [Terminal.readIn]: what is held, then the rest of the input. */
    public fun readAll(maxBytes: Long?): Result<ByteArray, ReadError> = lock.withLock {
        readAll(maxBytes, input::read)
    }

    /** [Terminal.readInLines]: each line as it is read, up to the end or the first error. */
    public fun lines(maxLineBytes: Int?): Sequence<Result<String, ReadError>> =
        input.lines(maxLineBytes) { next -> lock.withLock(next) }

    /** [Terminal.readInRecords]: each record as it is read, up to the end or the first error. */
    public fun records(
        separator: Byte,
        maxRecordBytes: Int?,
    ): Sequence<Result<OsString, ReadError>> = records(separator, maxRecordBytes, keepSeparator = false)

    /** [Terminal.readInRecordsWithSeparator]: each record and its separator as it is read, as [records] reads them. */
    public fun recordsWithSeparator(
        separator: Byte,
        maxRecordBytes: Int?,
    ): Sequence<Result<OsString, ReadError>> = records(separator, maxRecordBytes, keepSeparator = true)

    private fun records(
        separator: Byte,
        maxRecordBytes: Int?,
        keepSeparator: Boolean,
    ): Sequence<Result<OsString, ReadError>> = input
        .records(separator, maxRecordBytes, keepSeparator) { next -> lock.withLock(next) }
        .map { record -> record.map(OsString::fromSystemBytes) }
}
