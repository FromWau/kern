package com.fromwau.kern.process

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.ResultError

/** Why [handleWriteSignals] or [endByBrokenPipe] did nothing. */
public sealed interface WriteSignalError : ResultError {
    /**
     * No process here can end by `SIGPIPE`: the JVM catches it, Android blocks it, Node ignores it, and Windows, WASI
     * and a browser have none.
     */
    public data object Unsupported : WriteSignalError

    /** The system refused. [code] is its `errno`. */
    public data class System(val code: Int) : WriteSignalError
}

/**
 * Makes a failed write an error instead of the end of the process: a write to a pipe or socket whose reader is gone
 * then fails with `EPIPE` (kern:terminal's `WriteError.BrokenPipe`), and one past the file size limit (`ulimit -f`)
 * with `EFBIG`, rather than the process dying by `SIGPIPE` or `SIGXFSZ`.
 *
 * ```kotlin
 * fun main() {
 *     val terminal = defaultTerminal()
 *     handleWriteSignals().onError { terminal.err("a closed pipe still ends this program: $it\n") }
 *     // ... writes that may meet a closed pipe ...
 * }
 * ```
 *
 * On Linux and Android native it gives both signals a handler that does nothing. Programs your program starts get
 * them back at their default, so `yes` started from it still stops quietly in `yes | head`. It also replaces an
 * ignore, which your program usually inherited: Python's `os.system` starts programs with both ignored.
 * A handler your program set stays, except a three-argument (`SA_SIGINFO`) one on Android native: Android 5 and 6
 * install their crash reporter there before `main`, which would end the process anyway.
 *
 * Elsewhere a failed write is already an error and the call changes nothing: the JVM catches both signals, Node
 * ignores both, and Windows, WASI and a browser have neither. An Android app's runtime blocks `SIGPIPE`; a write past
 * `ulimit -f` would still end the app, but apps run without that limit.
 *
 * Call it first thing in `main`. It changes the whole process, every thread and library in it. A `kill -PIPE` from
 * outside then no longer ends it, but interrupts a thread waiting in `poll`, `epoll_wait` or a sleep, which returns
 * `EINTR`.
 *
 * Kotlin/Native's `println` drops write errors. Under this call a loop that only prints never learns that its reader
 * is gone, and output past `ulimit -f` is lost while the program exits 0. Write through kern:terminal, which reports
 * both.
 *
 * @return success once a failed write is an error here, or the system's refusal, with nothing changed.
 */
public fun handleWriteSignals(): EmptyResult<WriteSignalError> = installWriteSignals()

/**
 * Ends the process by `SIGPIPE`, as a program does that writes to a closed pipe without handling it, so the program
 * that started this one sees a death by signal 13 (a shell shows 141). Call it after [handleWriteSignals] once the
 * write failed and your cleanup is done, to end as GNU tools do in `tool | head`.
 *
 * ```kotlin
 * if (written.errorOrNull() is WriteError.BrokenPipe) {
 *     endByBrokenPipe()
 *     exitProcess(141)
 * }
 * ```
 *
 * On Linux and Android native it does not return: `SIGPIPE` goes back to its default and unblocked, and the process
 * raises it. Once a shutdown request has arrived it exits instead, and ends as any exit does then: after the
 * [onShutdownRequest] handler and as it decides, or as [stopOnShutdownRequest] decides. Called from that handler
 * itself, it still raises `SIGPIPE`. Elsewhere it answers [WriteSignalError.Unsupported] and the caller exits with 141
 * itself, kern:terminal's `BROKEN_PIPE_EXIT`.
 *
 * @return only when the process could not be ended this way: [WriteSignalError.Unsupported], or the system's refusal.
 */
@IgnorableReturnValue
public fun endByBrokenPipe(): EmptyResult<WriteSignalError> = raiseBrokenPipe()

/** Gives `SIGPIPE` and `SIGXFSZ` a no-op handler where they are at their default or ignored, all or nothing. */
internal expect fun installWriteSignals(): EmptyResult<WriteSignalError>

/** Ends the process by `SIGPIPE`, or answers why it cannot. */
internal expect fun raiseBrokenPipe(): EmptyResult<WriteSignalError>
