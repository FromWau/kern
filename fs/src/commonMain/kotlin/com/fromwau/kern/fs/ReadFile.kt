package com.fromwau.kern.fs

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.flatMap
import com.fromwau.kern.result.map
import com.fromwau.kern.result.mapError
import com.fromwau.kern.text.ChunkedLines
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import kotlinx.io.files.Path

/**
 * Opens this file for reading in steps, as lines or chunks, and keeps it open until you close the [ReadFile]: for a
 * file too large to read whole with [readBytes].
 *
 * ```kotlin
 * val log = Path("access.log").openRead().getOrElse { return warn(it) }
 * log.use { file ->
 *     for (line in file.lines(maxLineBytes = 65_536)) {
 *         val text = line.getOrElse { return warn(it) }
 *         if ("ERROR" in text) println(text)
 *     }
 * }
 * ```
 *
 * The file is opened and judged once, here, as [readBytes] opens and judges it: [trusted] and [accept] see the file
 * this call opened, and later reads read that file, wherever it is moved meanwhile.
 *
 * @param trusted refuses a file someone besides you may change, or one in a folder they may change, as [readBytes]
 *   refuses it.
 * @param streams opens a FIFO or a character device too, as [readBytes] opens it: the open may block until a FIFO's
 *   writer comes, and each read until it writes or closes.
 * @param accept asked about the file once it is open, before any of it is read, as [readBytes] asks it. A throw from
 *   this block is not caught, and is thrown from this call with the file closed.
 * @return the open file; or what [readBytes] answers for a file it would not read.
 */
public fun Path.openRead(
    trusted: Boolean = false,
    streams: Boolean = false,
    accept: ((FileInfo) -> Boolean)? = null,
): Result<ReadFile, FileError.ReadFileError> = openReadFile(trusted, streams, accept)

/** [openRead], as the class whose reads keep to [FileError.ReadFileError]. */
internal fun Path.openReadFile(
    trusted: Boolean,
    streams: Boolean,
    accept: ((FileInfo) -> Boolean)?,
): Result<SourceReadFile, FileError.ReadFileError> = readableMetadata(streams).flatMap {
    if (trusted) untrustedFolder()?.let { return Err(it) }
    openChecked(accept, trusted, streams).map { SourceReadFile(this, it) }
}

/**
 * A file [openRead] opened, read from its start in steps. [read] and [lines] draw on one buffer, so they mix: what
 * [lines] read past the line it handed out comes first from the next call of either.
 *
 * ```kotlin
 * file.openRead().getOrElse { return warn(it) }.use { opened ->
 *     val header = opened.lines(maxLineBytes = 256).firstOrNull()?.getOrElse { return warn(it) }
 *     val body = ByteArray(4096)
 *     val count = opened.read(body).getOrElse { return warn(it) }
 *     println("$header, then $count bytes")
 * }
 * ```
 *
 * Nothing here throws. Use it from one thread at a time, and close it once no call is running: a [read] or [lines]
 * after [close] fails with [FileError.Closed]. Closing it again does nothing.
 */
public interface ReadFile : AutoCloseable {
    /** The path the file was opened at, which may name another file or nothing by now. */
    public val path: Path

    /**
     * Reads the next bytes into [into], up to its size. Fewer may come before the end, such as from a FIFO whose
     * writer wrote less so far. An empty [into] reads nothing and answers `Ok(0)`, as at the end.
     *
     * @return how many bytes were read, 0 at the end; [FileError.Inaccessible] when the read failed, such as on a
     *   disk that went away; [FileError.Closed] after [close].
     */
    public fun read(into: ByteArray): Result<Int, FileError>

    /**
     * Each line as it is read, `\n` or `\r\n` left out and a lone `\r` kept, up to the end or the first error, which
     * is the last item. A last line needs no `\n`. A line is decoded as UTF-8, and bytes that are not valid UTF-8 read
     * as U+FFFD. Stopping early leaves the rest for the next [read] or [lines].
     *
     * @param maxLineBytes the longest line handed out, in bytes; a longer one is [FileError.TooLarge] and ends the
     *   lines. Null hands out a line however long, which a file with no `\n` makes the whole file.
     * @return the lines; an item is [FileError.Inaccessible] when a read failed, or [FileError.Closed] after [close].
     */
    public fun lines(maxLineBytes: Int? = null): Sequence<Result<String, FileError>>
}

// What one read for lines asks for, held once lines are read; the file itself hands over at most 8 KiB a call.
private const val CHUNK_BYTES = 64 * 1024

/** A [ReadFile] on [source], the file opened at [path], whose own reads fail as [FileError.ReadFileError]. */
internal class SourceReadFile(
    override val path: Path,
    private val source: FileSource,
) : ReadFile {
    private val staged = Buffer()
    private val input = ChunkedLines<FileError>(
        CHUNK_BYTES,
        readChunk = { readSource(it) },
        tooLong = { limit, atLeast -> FileError.TooLarge(path, limit, atLeast) },
    )
    private var closed = false

    override fun read(into: ByteArray): Result<Int, FileError> =
        if (closed) Err(FileError.Closed(path)) else input.read(into)

    override fun lines(maxLineBytes: Int?): Sequence<Result<String, FileError>> =
        input.lines(maxLineBytes) { next -> if (closed) Err(FileError.Closed(path)) else next() }

    /** Up to [maxBytes] from the file's start, all of it when shorter: [readPrefix], before any other read. */
    fun prefix(maxBytes: Long): Result<ByteArray, FileError.ReadFileError> {
        val prefix = Buffer()
        try {
            while (prefix.size < maxBytes) {
                if (source.readAtMostTo(prefix, maxBytes - prefix.size) <= 0) break
            }
        } catch (e: Exception) {
            return Err(inaccessible(path, e))
        }
        return Ok(prefix.readByteArray())
    }

    /** Reads the file's next bytes into [into], up to its size: how many, 0 at the end. */
    private fun readSource(into: ByteArray): Result<Int, FileError.ReadFileError> = try {
        val read = source.readAtMostTo(staged, into.size.toLong()).toInt()
        var copied = 0
        // One copy takes a single segment of the buffer, and a read may have filled several.
        while (copied < read) copied += staged.readAtMostTo(into, copied, read)
        Ok(copied)
    } catch (e: Exception) {
        Err(inaccessible(path, e))
    }

    override fun close() {
        if (closed) return
        closed = true
        source.closeQuietly()
    }
}

/** [file], opened by a stage's writer, its errors naming each path in the stage as [shown] names it once placed. */
internal class ShownReadFile(
    private val file: ReadFile,
    private val shown: (FileError) -> FileError,
) : ReadFile by file {
    override fun read(into: ByteArray): Result<Int, FileError> = file.read(into).mapError(shown)

    override fun lines(maxLineBytes: Int?): Sequence<Result<String, FileError>> =
        file.lines(maxLineBytes).map { it.mapError(shown) }
}
