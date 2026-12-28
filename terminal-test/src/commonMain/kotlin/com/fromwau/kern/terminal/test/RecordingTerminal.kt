package com.fromwau.kern.terminal.test

import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.terminal.ReadError
import com.fromwau.kern.terminal.StandardInput
import com.fromwau.kern.terminal.Stream
import com.fromwau.kern.terminal.Terminal
import com.fromwau.kern.terminal.WriteError
import com.fromwau.kern.text.decodeUtf8
import com.fromwau.kern.text.encodeUtf8
import com.fromwau.kern.text.hasUnpairedSurrogate
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock

/**
 * A [Terminal] for tests: it keeps what each stream was sent, hands [readIn], [readInLines], [readInRecords] and
 * [readInRecordsWithSeparator] the input you give it, and fails a stream's writes or the reads when you tell it to.
 *
 * ```kotlin
 * val terminal = RecordingTerminal()
 * terminal.failWith(WriteError.BrokenPipe(Stream.Out))
 *
 * val exitCode = runCli(terminal, "--help")
 *
 * assertEquals(BROKEN_PIPE_EXIT, exitCode)
 * assertEquals("", terminal.out)
 * ```
 *
 * Each parameter but the input is what the property of the same name answers. Writes from several threads are kept in
 * the order they were made. The input is read as a real standard input is, through the same code, so [readIn],
 * [readInLines], [readInRecords] and [readInRecordsWithSeparator] answer as they would in a real run.
 *
 * @param input the bytes standard input holds, as one read hands them out. Copied, so changing the array afterwards
 *   changes nothing.
 * @param inputPieces the bytes standard input holds, one piece for each read, so a test can put a line's end or a
 *   character's bytes across two reads. Copied. It replaces [input] when given.
 */
public class RecordingTerminal(
    override val columns: Int = 0,
    override val ansi: Boolean = false,
    override val errAnsi: Boolean = false,
    override val outIsTerminal: Boolean = false,
    override val errIsTerminal: Boolean = false,
    override val inIsTerminal: Boolean = false,
    override val isLinuxConsole: Boolean = false,
    input: ByteArray = ByteArray(0),
    inputPieces: List<ByteArray> = listOf(input),
) : Terminal {
    private val lock = reentrantLock()
    private val recorded = mutableListOf<Write>()
    private val lost = mutableListOf<Write>()
    private val failures = mutableMapOf<Stream, WriteError>()
    private val unread = ArrayDeque(inputPieces.map { it.copyOf() })
    private var readFailure: ReadError? = null
    private val standardInput = StandardInput(::readChunk)

    /**
     * Everything written to standard output, except the writes that failed, as UTF-8 text: bytes that are no UTF-8
     * show as U+FFFD, half of a surrogate pair as that half, and a character whose bytes came in two writes shows
     * whole. [outBytes] has the bytes themselves.
     */
    public val out: String
        get() = bytesOf(Stream.Out).decodeUtf8()

    /** Everything written to standard error, except the writes that failed, as UTF-8 text, as [out] reads it. */
    public val err: String
        get() = bytesOf(Stream.Err).decodeUtf8()

    /**
     * Every byte written to standard output, except the writes that failed, exactly as written: text as UTF-8, and
     * bytes and names as they were given. Each read is a copy.
     */
    public val outBytes: ByteArray
        get() = bytesOf(Stream.Out)

    /** Every byte written to standard error, except the writes that failed, as [outBytes] keeps them. */
    public val errBytes: ByteArray
        get() = bytesOf(Stream.Err)

    /**
     * Every write to either stream in the order it was made, except the writes that failed. Use it to pin the order
     * of standard output and standard error, as `2>&1` shows them.
     *
     * Each read is a copy: a later write does not change a list you already hold.
     */
    public val writes: List<Write>
        get() = lock.withLock { recorded.toList() }

    /**
     * Every write sent to a stream after [failWith] failed it, in the order made. Use it to pin what your code
     * tried to write to a broken stream, such as the message a CLI writes about the failure to the stream that failed.
     *
     * Each read is a copy, as with [writes].
     */
    public val lostWrites: List<Write>
        get() = lock.withLock { lost.toList() }

    override fun out(bytes: ByteArray): Unit = write(Write(Stream.Out, bytes))

    override fun err(bytes: ByteArray): Unit = write(Write(Stream.Err, bytes))

    /**
     * Fails every later write to [error]'s stream: those writes go to [lostWrites] instead of [writes], [out] or [err],
     * and [writeResult] reports [error] from now on. A later call for the same stream replaces it.
     */
    public fun failWith(error: WriteError) {
        lock.withLock { failures[error.stream] = error }
    }

    /**
     * Fails every later read of the input with [error], as a failing standard input does: lines an earlier
     * [readInLines] already read ahead still come first. A later call replaces it.
     */
    public fun failWith(error: ReadError) {
        lock.withLock { readFailure = error }
    }

    override fun readIn(maxBytes: Long?): Result<ByteArray, ReadError> = standardInput.readAll(maxBytes)

    override fun readInLines(maxLineBytes: Int?): Sequence<Result<String, ReadError>> =
        standardInput.lines(maxLineBytes)

    override fun readInRecords(
        separator: Byte,
        maxRecordBytes: Int?,
    ): Sequence<Result<OsString, ReadError>> = standardInput.records(separator, maxRecordBytes)

    override fun readInRecordsWithSeparator(
        separator: Byte,
        maxRecordBytes: Int?,
    ): Sequence<Result<OsString, ReadError>> = standardInput.recordsWithSeparator(separator, maxRecordBytes)

    /** The next piece of input, as much of it as fits in [buffer]: how many bytes, 0 once all of it was read. */
    private fun readChunk(buffer: ByteArray): Result<Int, ReadError> = lock.withLock {
        readFailure?.let { return@withLock Err(it) }
        while (unread.firstOrNull()?.isEmpty() == true) unread.removeFirst()
        val piece = unread.removeFirstOrNull() ?: return@withLock Ok(0)
        val count = minOf(piece.size, buffer.size)
        piece.copyInto(buffer, 0, 0, count)
        if (count < piece.size) unread.addFirst(piece.copyOfRange(count, piece.size))
        Ok(count)
    }

    override fun writeResult(): EmptyResult<WriteError> = lock.withLock { failures[Stream.Out] ?: failures[Stream.Err] }
        ?.let { Err(it) }
        ?: Ok(Unit)

    override fun writeResult(stream: Stream): EmptyResult<WriteError> = lock.withLock { failures[stream] }
        ?.let { Err(it) }
        ?: Ok(Unit)

    private fun bytesOf(stream: Stream): ByteArray {
        val own = lock.withLock { recorded.filter { it.stream == stream } }
        val bytes = ByteArray(own.sumOf { it.units.size })
        var size = 0
        for (write in own) {
            write.units.copyInto(bytes, size)
            size += write.units.size
        }
        return bytes
    }

    private fun write(write: Write) {
        lock.withLock {
            if (write.stream in failures) lost += write else recorded += write
        }
    }
}

/**
 * One write a [RecordingTerminal] saw: the bytes sent to [stream]. A write of text is its UTF-8, so
 * `Write(stream, "é")` equals the write of the bytes `C3 A9`.
 */
public class Write(
    public val stream: Stream,
    bytes: ByteArray,
) {
    /** A write of [text] to [stream], as its UTF-8. */
    public constructor(stream: Stream, text: String) : this(stream, text.encodeUtf8())

    // Copied, so changing the array given afterwards changes nothing.
    internal val units: ByteArray = bytes.copyOf()

    /** The bytes written, as UTF-8 text: what is no UTF-8 shows as U+FFFD, half of a surrogate pair as that half. */
    public val text: String
        get() = units.decodeUtf8()

    /** The bytes written. Each read is a copy. */
    public val bytes: ByteArray
        get() = units.copyOf()

    override fun equals(other: Any?): Boolean =
        other is Write && stream == other.stream && units.contentEquals(other.units)

    override fun hashCode(): Int = 31 * stream.hashCode() + units.contentHashCode()

    // Bytes that are no UTF-8, half of a surrogate pair among them, shown as their text would make two different writes
    // print alike in a failed assertion.
    override fun toString(): String = if (!text.hasUnpairedSurrogate() && text.encodeUtf8().contentEquals(units)) {
        "Write(stream=$stream, text=$text)"
    } else {
        "Write(stream=$stream, bytes=${units.contentToString()})"
    }
}
