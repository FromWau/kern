package com.fromwau.kern.terminal

import com.fromwau.kern.env.SystemVariables
import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import kotlinx.atomicfu.atomic
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/** What a platform knows about its own stdio. Policy over these answers lives in [toTerminal], never in an actual. */
internal class PlatformIo(
    /** Writes the bytes to standard output as they are; text reaches it as UTF-8. */
    val writeOut: (ByteArray) -> Unit,
    val writeErr: (ByteArray) -> Unit,
    /** Whether standard output is a tty. */
    val isTty: () -> Boolean,
    /** Whether standard error is a tty. */
    val errIsTty: () -> Boolean = { false },
    /** Detected width in columns, or null where it cannot be detected: JVM, Android, WASI, a browser. */
    val width: () -> Int?,
    /** Whether the standard output handle can render ANSI escapes right now. */
    val ansiCapable: () -> Boolean,
    /** Whether the standard error handle can render ANSI escapes right now. */
    val errAnsiCapable: () -> Boolean = ansiCapable,
    // Lossy is enough: these variables are compared with ASCII words or checked for being set and not empty.
    val env: (String) -> String? = { name -> SystemVariables.getOs(name)?.toString() },
    /** Why a write to the stream failed, or null while every write to it landed. */
    val failureOf: (Stream) -> WriteError? = { null },
    /** Calls back once every write so far has landed or failed, for a platform that reports failures later. */
    val afterPendingWrites: (landed: () -> Unit) -> Unit = { landed -> landed() },
    /** Whether standard input is a tty. */
    val inIsTty: () -> Boolean = { false },
    /** Reads the next bytes of standard input into the buffer: how many, 0 at its end, or why the read failed. */
    val readInChunk: (buffer: ByteArray) -> Result<Int, ReadError> = { Ok(0) },
)

/** The platform's own stdio. Constructing it may configure the terminal (Windows VT mode and binary stdio). */
internal expect fun platformIo(): PlatformIo

/**
 * The real terminal for this process, with [ansiEnabled] and [resolveColumns] already applied.
 *
 * In a Windows native (mingwX64) build the first call also opts each console stream into virtual-terminal processing
 * and puts stdout and stderr in binary mode, both of which must happen before anything is written, so ask for it early
 * rather than per line. A console is written as UTF-16 and its code page left alone. The JVM on Windows does neither.
 */
public fun defaultTerminal(): Terminal = platformIo().let { io -> io.toTerminal(processInput(io)) }

// One for the process: what a terminal's readInLines read ahead must reach the reads of every terminal made later.
private val sharedInput = atomic<StandardInput?>(null)

/** The process's standard input, made from the first [io] that asks for it. */
private fun processInput(io: PlatformIo): StandardInput {
    sharedInput.value?.let { return it }
    val made = StandardInput(io.readInChunk)
    // Another thread may have made one first; that one is the process's then.
    sharedInput.compareAndSet(null, made)
    return sharedInput.value ?: made
}

/**
 * Applies the shared width and colour policy to a platform's answers. Each probe runs at the first read that needs it,
 * once, so a program that never asks pays for none of them.
 */
internal fun PlatformIo.toTerminal(input: StandardInput = StandardInput(readInChunk)): Terminal {
    val outTty = lazy(isTty)
    val errTty = lazy(errIsTty)
    return object : Terminal {
        override fun out(bytes: ByteArray) = writeOut(bytes)

        override fun err(bytes: ByteArray) = writeErr(bytes)

        override val columns: Int by lazy { resolveColumns(env, width()) }

        override val ansi: Boolean by lazy { ansiEnabled(outTty.value, env, ansiCapable()) }

        override val errAnsi: Boolean by lazy { ansiEnabled(errTty.value, env, errAnsiCapable()) }

        override val outIsTerminal: Boolean by outTty

        override val errIsTerminal: Boolean by errTty

        override val inIsTerminal: Boolean by lazy(inIsTty)

        override val isLinuxConsole: Boolean by lazy { isLinuxConsole(env("TERM")) }

        override fun readIn(maxBytes: Long?): Result<ByteArray, ReadError> = input.readAll(maxBytes)

        override fun readInLines(maxLineBytes: Int?): Sequence<Result<String, ReadError>> = input.lines(maxLineBytes)

        override fun readInRecords(
            separator: Byte,
            maxRecordBytes: Int?,
        ): Sequence<Result<OsString, ReadError>> = input.records(separator, maxRecordBytes)

        override fun readInRecordsWithSeparator(
            separator: Byte,
            maxRecordBytes: Int?,
        ): Sequence<Result<OsString, ReadError>> = input.recordsWithSeparator(separator, maxRecordBytes)

        override fun writeResult(): EmptyResult<WriteError> =
            (failureOf(Stream.Out) ?: failureOf(Stream.Err))?.let { Err(it) } ?: Ok(Unit)

        override fun writeResult(stream: Stream): EmptyResult<WriteError> =
            failureOf(stream)?.let { Err(it) } ?: Ok(Unit)

        override fun afterWrites(block: (EmptyResult<WriteError>) -> Unit) = afterPendingWrites {
            super.afterWrites(block)
        }

        override suspend fun awaitWriteResult(): EmptyResult<WriteError> =
            suspendCoroutine { answered -> afterPendingWrites { answered.resume(writeResult()) } }
    }
}

private fun isLinuxConsole(term: String?): Boolean = term == "linux" || term.orEmpty().startsWith("linux-")

/**
 * Every chunk [readChunk] gives up to the end, or [ReadError.TooLarge] once more than [maxBytes] arrived, reading no
 * further than the one byte past it, as kern-fs reads a stream.
 */
internal fun readAll(
    maxBytes: Long?,
    readChunk: (buffer: ByteArray) -> Result<Int, ReadError>,
): Result<ByteArray, ReadError> {
    // Below zero no byte fits, so even an empty input is too large, as kern-fs answers for an empty file.
    val tooMany = if (maxBytes == null || maxBytes == Long.MAX_VALUE) null else maxOf(maxBytes + 1, 0)
    if (maxBytes != null && tooMany == 0L) return Err(ReadError.TooLarge(maxBytes, 0))
    val buffer = ByteArray(READ_CHUNK_BYTES)
    var bytes = ByteArray(0)
    var size = 0
    while (true) {
        val room = tooMany?.minus(size)
        val target = if (room != null && room < buffer.size) ByteArray(room.toInt()) else buffer
        val count = when (val read = readChunk(target)) {
            is Result.Success -> read.value
            is Result.Error -> return read
        }
        if (count == 0) return Ok(bytes.copyOf(size))
        if (size + count > bytes.size) bytes = bytes.copyOf(maxOf(bytes.size * 2, size + count))
        target.copyInto(bytes, size, 0, count)
        size += count
        if (maxBytes != null && tooMany != null && size >= tooMany) return Err(ReadError.TooLarge(maxBytes, tooMany))
    }
}

internal const val READ_CHUNK_BYTES = 64 * 1024

/**
 * Whether ANSI colour should be emitted, in one place so every caller agrees. Precedence: `NO_COLOR` >
 * `FORCE_COLOR`/`CLICOLOR_FORCE` > [supported] > `CLICOLOR=0`/dumb `TERM` > whether the handle is a real
 * tty. Forcing colour asks for the escapes regardless of what the handle can render right now, so it alone
 * bypasses [supported].
 *
 * [defaultTerminal] applies this for you. Call it directly only when you own the IO and still want the
 * standard answer, passing your own [env] lookup. A throw from [env] is not caught.
 */
public fun ansiEnabled(isTty: Boolean, env: (String) -> String?, supported: Boolean = true): Boolean =
    when {
        // Per the NO_COLOR spec (no-color.org), only a present AND non-empty value disables colour; an
        // empty value is treated as not-set, so it falls through to the rest of the ladder.
        !env("NO_COLOR").isNullOrEmpty() -> false
        env("FORCE_COLOR").forcesColor() || env("CLICOLOR_FORCE").forcesColor() -> true
        !supported -> false
        env("CLICOLOR") == "0" -> false
        env("TERM") == "dumb" -> false
        else -> isTty
    }

/**
 * `FORCE_COLOR` and `CLICOLOR_FORCE` both force colour when set to anything other than `"0"` or `"false"`. An
 * empty value counts as not set, as it does for `NO_COLOR`.
 */
private fun String?.forcesColor(): Boolean = !isNullOrEmpty() && this != "0" && this != "false"

/**
 * Terminal width: the `COLUMNS` environment variable wins, then the [detected] width, then 80. A throw from [env] is
 * not caught.
 */
public fun resolveColumns(env: (String) -> String?, detected: Int? = null): Int =
    env("COLUMNS")?.toIntOrNull()?.takeIf { it > 0 }
        ?: detected?.takeIf { it > 0 }
        ?: 80
