package com.fromwau.kern.terminal

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.text.encodeUtf8

/** Exit code for a truncated output pipe: the shell's 128+N "killed by signal N" convention, N = SIGPIPE (13). */
public const val BROKEN_PIPE_EXIT: Int = 128 + 13

/**
 * Where text goes. [defaultTerminal] hands you the process's real stdout/stderr. In a test, use `RecordingTerminal`
 * from `kern:terminal-test`, or implement this yourself: a terminal of your own implements the byte [out] and [err],
 * which text and names reach as their bytes.
 *
 * ```kotlin
 * class Recorder : Terminal {
 *     val written = StringBuilder()
 *     override fun out(bytes: ByteArray) { written.append(bytes.decodeToString()) }
 *     override fun err(bytes: ByteArray) = Unit
 * }
 * ```
 *
 * A terminal of your own that implements only those two has a [columns] of 0, [ansi], [errAnsi], [outIsTerminal],
 * [errIsTerminal], [inIsTerminal] and [isLinuxConsole] false, every write succeeds and [readIn] reads nothing: no
 * wrapping and no escape codes unless something says otherwise. To report failures, override [writeResult]; the
 * per-stream [writeResult], [afterWrites] and [awaitWriteResult] read it.
 *
 * A wrapper written `object : Terminal by inner` that overrides only the byte [out] sees no text and no names: Kotlin
 * delegation hands `out(text)` and `out(name)` to `inner` directly, so override those too where the wrapper must see
 * every write.
 */
public interface Terminal {
    /**
     * Writes [bytes] to standard output exactly as they are, as Rust's `stdout().write_all` does: no encoding and no
     * newline, so a NUL, a CRLF or bytes that are no UTF-8 reach a pipe or a file unchanged. Text and bytes go out in
     * the order they were written, through the same stream, and fail as [writeResult] reports. On the JVM and Android
     * an interrupt of the writing thread is no failed write: this throws the `InterruptedIOException` the stream
     * raised, with the thread still interrupted.
     *
     * A Windows console takes text rather than bytes, so there each call's bytes are read as UTF-8 and shown as that
     * text, each part that is no UTF-8 as U+FFFD but for an unpaired surrogate; a character split across two calls
     * shows as U+FFFD too. A pipe or a file gets the bytes unchanged on Windows as well.
     */
    public fun out(bytes: ByteArray)

    /** Writes [bytes] to standard error exactly as they are, as [out] writes them to standard output. */
    public fun err(bytes: ByteArray)

    /**
     * Writes [text] to standard output as UTF-8, each unpaired surrogate as its own three bytes, through [out]
     * for bytes. No newline is added, so include one when you want one.
     */
    public fun out(text: String): Unit = out(text.encodeUtf8())

    /** Writes [text] to standard error as UTF-8, as [out] writes it to standard output. */
    public fun err(text: String): Unit = err(text.encodeUtf8())

    /**
     * Writes [name] to standard output as its [OsString.encodedBytes], through [out] for bytes, so a record read with
     * [readInRecordsWithSeparator] goes back out byte for byte, its NUL included when it had one, as `head -z` copies
     * what `find -print0` wrote:
     *
     * ```kotlin
     * // find . -print0 | app | xargs -0 ls
     * for (record in terminal.readInRecordsWithSeparator(separator = 0)) {
     *     terminal.out(record.getOrElse { return fail(it) })
     * }
     * ```
     */
    public fun out(name: OsString): Unit = out(name.encodedBytes())

    /** Writes [name] to standard error as its [OsString.encodedBytes], as [out] writes it to standard output. */
    public fun err(name: OsString): Unit = err(name.encodedBytes())

    /**
     * Usable width in columns, or 0 when unknown, which means "do not wrap". [defaultTerminal] reads it once, the first
     * time you ask, so it does not follow a later resize of the window.
     */
    public val columns: Int get() = 0

    /** Whether ANSI colour is appropriate for standard output right now. */
    public val ansi: Boolean get() = false

    /**
     * Whether ANSI colour is appropriate for standard error right now, decided like [ansi] but for that stream, so
     * `2>file` stays plain while standard output is a terminal. On the JVM on Windows, and on macOS without native
     * access, [errIsTerminal] is false, so there it is true only when `FORCE_COLOR` or `CLICOLOR_FORCE` asks for colour.
     */
    public val errAnsi: Boolean get() = false

    /**
     * Whether standard output is a terminal, from the probe that decides [ansi]. Use it for layout, as in
     * `if (terminal.outIsTerminal) terminal.columns else 0`: [columns] falls back to standard error's width when
     * standard output is piped, so it is no evidence that standard output is a terminal.
     *
     * The JVM asks each stream on its own on Linux, and on macOS where it runs on JDK 22 or newer with native access,
     * as `--enable-native-access=ALL-UNNAMED` gives it. Elsewhere it can only ask whether standard input and output are
     * both terminals, so there a piped standard input makes this false.
     */
    public val outIsTerminal: Boolean get() = false

    /**
     * Whether standard error is a terminal, from the probe that decides [errAnsi]. Always false where the JVM cannot
     * ask a stream on its own, which [outIsTerminal] lists.
     */
    public val errIsTerminal: Boolean get() = false

    /**
     * Whether standard input is a terminal: true when a person may be typing, false for a pipe, a file or nothing at
     * all. Use it to skip a prompt or to refuse to wait for input nobody will type. Where the JVM cannot ask a stream
     * on its own, which [outIsTerminal] lists, a redirected standard output makes it false. A browser has no standard
     * input, so there it is false.
     */
    public val inIsTerminal: Boolean get() = false

    /**
     * Whether the terminal is Linux's own text console, as on `/dev/tty1`, and not a terminal emulator: `TERM` is
     * `linux`, or a variant of it such as `linux-16color`. It has few colours and a small font, so draw with plain
     * characters there:
     *
     * ```kotlin
     * val border = if (terminal.isLinuxConsole) "+--+" else "╭──╮"
     * ```
     *
     * Over ssh this is the console the user sits at, as ssh passes `TERM` on. It says nothing of whether a stream is
     * redirected, which [outIsTerminal] does. False inside tmux or screen, which set a `TERM` of their own.
     */
    public val isLinuxConsole: Boolean get() = false

    /**
     * Every byte of standard input up to its end, exactly as it was written: no newline or encoding translation, so a
     * CRLF, a byte order mark or bytes that are no valid UTF-8 come through as they are. It blocks until the writer
     * closes its end, or, at a terminal, until the user ends the input, as Ctrl-D does on Linux and macOS and a line
     * starting with Ctrl-Z does on Windows native, where what is typed at the console comes as UTF-8.
     * Read it once: the first call uses it up, so a second finds nothing more in a pipe or a file, and at a terminal
     * waits for the user to type again.
     *
     * ```kotlin
     * val text = terminal.readIn(maxBytes = 1_048_576).getOrElse { return fail(it) }.decodeToString()
     * ```
     *
     * It reads whatever standard input is, a pipe, a file, a socket or a device, so give [maxBytes] when it may never
     * end, as `/dev/zero` does. The default answers an empty input, as a process whose standard input is `/dev/null`
     * reads. On the JVM and Android an interrupt of the reading thread is no [ReadError]: this throws the
     * `InterruptedIOException` the stream raised, with the thread still interrupted.
     *
     * @param maxBytes the most bytes read; once more than that arrives, the read stops with [ReadError.TooLarge].
     *   Null reads it all, however much that is.
     * @return the bytes, or why they could not be read.
     */
    public fun readIn(maxBytes: Long? = null): Result<ByteArray, ReadError> = Ok(ByteArray(0))

    /**
     * Standard input line by line, read as you take the lines: stop whenever you like, and the read stops too, so a
     * program can take the first line of an input that never ends, as `head -n 1` does.
     *
     * ```kotlin
     * val first = terminal.readInLines().firstOrNull() ?: return 0
     * terminal.out(first.getOrElse { return fail(it) } + "\n")
     * ```
     *
     * - A line ends at `\n` or `\r\n`, which it leaves out. A lone `\r` stays in the line. The last line comes even
     *   without a `\n` after it.
     * - Lines are decoded as UTF-8. Bytes that are not valid UTF-8 become `�` (U+FFFD), but for an unpaired
     *   surrogate as [out] writes it, and the line still comes.
     * - A read that fails is the last item, as [ReadError] like [readIn]'s.
     * - Each read takes what the system hands over, up to 64 KiB, so it may take more than the line. What it took past
     *   the line you stopped at is kept, and a later [readInLines] or [readIn], of any terminal [defaultTerminal]
     *   gives, goes on from there. A program you start afterwards does not see it.
     * - Each line read blocks until it has arrived, as [readIn] does.
     * - A [Terminal] of your own that overrides [readIn] has no lines unless it overrides this too.
     *
     * @param maxLineBytes the most bytes in one line, not counting its ending. A longer line is
     *   [ReadError.TooLarge], the last item. Null allows any line one array can hold, up to about 2 GiB.
     * @return the lines, each one or why it could not be read.
     */
    public fun readInLines(maxLineBytes: Int? = null): Sequence<Result<String, ReadError>> = emptySequence()

    /**
     * Standard input as records, each the bytes up to the next [separator], read as you take them, as Rust's
     * `BufRead::split` reads them. With a NUL separator it reads what `find -print0` writes and `xargs -0` reads, where
     * a name may hold a newline but never a NUL:
     *
     * ```kotlin
     * // find . -print0 | app
     * for (record in terminal.readInRecords(separator = 0)) {
     *     val name = record.getOrElse { return fail(it) }
     *     terminal.out(name.toEscapedString() + "\n")
     * }
     * ```
     *
     * - The separator is left out. The last record comes even without a separator after it, an empty input has no
     *   record, and two separators in a row hold an empty one.
     * - A record is never decoded: its bytes come as they were written, so a name that is not UTF-8 comes exactly. On
     *   Windows they are taken as the name's WTF-8: a record in UTF-8, as what is typed at the console always is, is
     *   the name it spells, and one that is not WTF-8 keeps its bytes, which every kern fs call refuses with
     *   `NameProblem.NotWtf8`.
     * - A failed read, reading ahead, blocking and a [Terminal] of your own are as for [readInLines], and records mix
     *   with lines and [readIn]: each goes on where the last stopped.
     *
     * @param separator the byte that ends a record, 0 for NUL.
     * @param maxRecordBytes the most bytes in one record, not counting its separator. A longer record is
     *   [ReadError.TooLarge], the last item. Null allows any record one array can hold, up to about 2 GiB.
     * @return the records, each one or why it could not be read.
     */
    public fun readInRecords(
        separator: Byte,
        maxRecordBytes: Int? = null,
    ): Sequence<Result<OsString, ReadError>> = emptySequence()

    /**
     * Standard input as records, each the bytes up to and including the next [separator], read as you take them, as
     * Rust's `BufRead::read_until` reads them. Joined, the records are the input byte for byte, so a program that
     * writes each one back with [out] copies its input exactly, as `head -z` does:
     *
     * ```kotlin
     * // printf 'a\0b' | app | od -c   prints a \0 b
     * for (record in terminal.readInRecordsWithSeparator(separator = 0)) {
     *     terminal.out(record.getOrElse { return fail(it) })
     * }
     * ```
     *
     * - Each record ends with its separator, except a last record the input ended without one: that is how a reader
     *   tells the two apart. An empty input has no record, and a separator right after another is a record of its own.
     * - Everything else is as for [readInRecords]: the bytes come as they were written, never decoded; a failed read,
     *   reading ahead and blocking are the same; and both kinds of records mix with lines and [readIn].
     *
     * @param separator the byte that ends a record, 0 for NUL.
     * @param maxRecordBytes the most bytes in one record, not counting its separator, so a record that [readInRecords]
     *   would hand out comes here too. A longer record is [ReadError.TooLarge], the last item. Null allows any record
     *   one array can hold, up to about 2 GiB.
     * @return the records, each one or why it could not be read.
     */
    public fun readInRecordsWithSeparator(
        separator: Byte,
        maxRecordBytes: Int? = null,
    ): Sequence<Result<OsString, ReadError>> = emptySequence()

    /**
     * Whether every write so far reached its destination, or why one did not: standard output's failure before
     * standard error's. A stream writes nothing after its first failure. Ask after writing instead of reporting a
     * false success. A [WriteError.BrokenPipe] is the reader's choice and is usually reported through
     * [BROKEN_PIPE_EXIT] alone; a [WriteError.Refused] lost output the user expected. Linux, macOS, Windows native
     * and WASI tell the two apart, and the JVM answers [WriteError.Unknown] for both. Node reports a failure only
     * after the write returns, so there ask [afterWrites] or [awaitWriteResult] instead. The default success is right
     * for any terminal whose writes cannot fail quietly; a terminal that can fail overrides this one, and the
     * per-stream [writeResult] reads it.
     */
    public fun writeResult(): EmptyResult<WriteError> = Ok(Unit)

    /**
     * [writeResult] for [stream] alone: a failure on the other stream neither hides this one's nor stands in for it.
     * The default reads [writeResult], so a terminal that only overrides that one reports at most the stream it names.
     */
    public fun writeResult(stream: Stream): EmptyResult<WriteError> {
        val failure = writeResult().errorOrNull()
        return if (failure != null && failure.stream == stream) Err(failure) else Ok(Unit)
    }

    /**
     * [writeResult], once every write so far has landed or failed. Under Node a failed write is reported after it
     * returns, so [writeResult] right after writing answers success, and this waits for Node's answer instead: a
     * closed pipe is [WriteError.BrokenPipe] and any other failure [WriteError.Unknown]. Everywhere else a write has
     * landed or failed when it returns, so this answers at once. Code that does not suspend calls [afterWrites].
     */
    public suspend fun awaitWriteResult(): EmptyResult<WriteError> = writeResult()

    /**
     * Calls [block] once with [writeResult], once every write so far has landed or failed: the form of
     * [awaitWriteResult] for code that does not suspend, such as a Kotlin/Native `main`. The example ends the process
     * with kern:process's `exit`, which every target has.
     *
     * ```kotlin
     * terminal.afterWrites { written -> exit(if (written is Result.Success) 0 else 1) }
     * ```
     *
     * Make it your last call. On the JVM, Android, Kotlin/Native and WASI [block] runs before this returns, so code
     * after the call runs after [block]. Under Node [block] runs later, from Node's event loop, once Node has answered
     * every write made before this call, so code after the call runs first. Those writes keep the process alive until
     * then, and nothing is left to write when [block] ends the process.
     *
     * A call from inside a block never runs inside it: its block runs once the running block returns. A loop that
     * writes a chunk and calls this again from its block therefore keeps a flat stack however many chunks it writes.
     * What a block throws reaches the outermost call, or is uncaught under Node, and the blocks still waiting on that
     * thread are dropped.
     */
    public fun afterWrites(block: (EmptyResult<WriteError>) -> Unit): Unit =
        afterWritesQueue().runOrQueue { block(writeResult()) }
}

/** The stream a [Terminal] writes to. */
public enum class Stream {
    /** Standard output, written by [Terminal.out]. */
    Out,

    /** Standard error, written by [Terminal.err]. */
    Err,
}

/** Why output did not reach its destination, and on which [stream]. */
public sealed interface WriteError : ResultError {
    /** The stream whose write failed. */
    public val stream: Stream

    /** The reader went away, as when a downstream `| head` stops reading. */
    public data class BrokenPipe(override val stream: Stream) : WriteError

    /**
     * The system refused the write for [cause], read from the error number [errno] it set. The causes a write can
     * meet: [SystemCause.NoSpace] (`ENOSPC`, `EDQUOT`), [SystemCause.BadDescriptor] (`EBADF`, as after `>&-`),
     * [SystemCause.FileTooLarge] (`EFBIG`, past `ulimit -f`, once kern:process's `handleWriteSignals()` keeps `SIGXFSZ`
     * from ending the process first), [SystemCause.InputOutput] (`EIO`, a failing device or a terminal that hung up;
     * under wasmtime also a full pipe its parent made non-blocking, which kern does not wait on, and from 48.0.0 on a
     * closed pipe),
     * [SystemCause.WouldBlock] (`EAGAIN`, a non-blocking stream that is full; native only, as kern waits where Node or
     * a WASI host answers it), [SystemCause.Denied] (`EPERM`, `EACCES`), [SystemCause.InvalidInput] (`EINVAL`),
     * [SystemCause.WriteZero] (a WASI host that took none of the bytes, or a Windows console that took none of the
     * text, with [errno] null) and [SystemCause.Other] for any number kern names no cause for. [errno] is the
     * platform's own number: the C library's errno on native targets, but the Win32 error `GetLastError` answers for a
     * Windows console, the preview1 errno under WASI, and on Node the negated `errno` of its error, the system's own on
     * Linux and macOS.
     */
    public data class Refused(
        override val stream: Stream,
        val cause: SystemCause,
        val errno: Int?,
    ) : WriteError

    /**
     * A write failed for a reason the platform does not report. The JVM and Android raise the same exception for a
     * closed pipe and a full disk, so there `app | head -1` ends up here too; [cause] is that exception, for you to
     * inspect or log. Node's own stream errors, such as a write after the stream ended, carry no error number and
     * also end up here, with [cause] null.
     */
    public data class Unknown(
        override val stream: Stream,
        val cause: Throwable? = null,
    ) : WriteError
}

/** Why standard input could not be read. */
public sealed interface ReadError : ResultError {
    /**
     * Standard input is a directory, as with `app < /tmp`. Kotlin/Native, Node and WASI report it where the system
     * does, as Linux does; the JVM and Android answer [Unknown].
     */
    public data object IsADirectory : ReadError

    /**
     * Standard input, or for [Terminal.readInLines] and [Terminal.readInRecords] one line or record of it, holds at
     * least [atLeastBytes] bytes, more than the caller's limit of [limitBytes]. It is a lower bound: the read stops
     * once it is past the limit instead of reading the rest, at one byte past it for [Terminal.readIn].
     */
    public data class TooLarge(
        val limitBytes: Long,
        val atLeastBytes: Long,
    ) : ReadError

    /**
     * This process has no standard input to read: a browser has none, and a descriptor 0 that is closed (`<&-`) or not
     * open for reading is none either, as the system's `EBADF` says.
     */
    public data object Unavailable : ReadError

    /**
     * The system refused the read for [cause], read from the error number [errno] it set: [SystemCause.InputOutput]
     * (`EIO`, a failing device, or a background job reading its terminal), [SystemCause.InvalidInput] (`EINVAL`) and
     * [SystemCause.Other] for any number kern names no cause for. [errno] is the platform's own number, as
     * [WriteError.Refused] describes: on Windows' console, the Win32 error `GetLastError` answers.
     */
    public data class Refused(
        val cause: SystemCause,
        val errno: Int?,
    ) : ReadError

    /**
     * A read failed for a reason the platform does not report: the JVM and Android raise every failure as the same
     * exception, a directory included. [cause] is that exception, for you to inspect or log; it is null on Node, whose
     * error it is not.
     */
    public data class Unknown(val cause: Throwable? = null) : ReadError
}

/**
 * This terminal with its colour decision replaced: [Terminal.ansi] is [out] and [Terminal.errAnsi] is [err], and
 * everything else is answered by this terminal. For an override such as a `--color=always|never` option:
 *
 * ```kotlin
 * val terminal = defaultTerminal().withAnsi(out = true, err = true)
 * ```
 */
public fun Terminal.withAnsi(out: Boolean, err: Boolean): Terminal = AnsiOverride(this, out, err)

private class AnsiOverride(
    terminal: Terminal,
    override val ansi: Boolean,
    override val errAnsi: Boolean,
) : Terminal by terminal
