@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.process

import com.fromwau.kern.host.reportUncaught
import com.fromwau.kern.host.signalExitCode
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/** A request from outside for the process to stop, and the exit code the process ends with after handling it. */
public enum class ShutdownRequest(
    /** The number of its signal, the same on every architecture Linux runs on. */
    internal val signal: Int,
    /** The name of its signal without the `SIG` prefix, as the JVM's `sun.misc.Signal` takes it. */
    internal val signalName: String,
) {
    /**
     * Ctrl-C: SIGINT, or a console's Ctrl-C or Ctrl-Break on Windows. On the JVM on Windows only Ctrl-C: Ctrl-Break
     * stays the JVM's thread dump.
     */
    Interrupt(2, "INT"),

    /**
     * SIGTERM, as sent by `kill`, a service manager or a container runtime. On native Windows the system shutting down,
     * which is also how `docker stop` ends a Windows container, with the time [Hangup] describes. On the JVM on Windows
     * also a console window closing, a logoff and a system shutdown, for each of which the JVM raises SIGTERM, with the
     * same time; a logoff reaches only a process in an interactive session, not a service.
     */
    Terminate(15, "TERM"),

    /**
     * SIGHUP, as when the terminal closes, or a console window closing on Windows. There Windows gives the process
     * `SPI_GETHUNGAPPTIMEOUT`, 5 seconds by default, after the event and then ends it, whatever the handler or `main`
     * is doing. The JVM on Windows has no SIGHUP and gives a console window closing as [Terminate].
     */
    Hangup(1, "HUP"),
    ;

    /**
     * 128 plus the signal's number: the code bash and dash show for a process this request's signal ended, and the
     * code the JVM exits with for it. POSIX only asks a shell for a code above 128.
     */
    public val exitCode: Int get() = signalExitCode(signal)
}

/** The request whose signal is numbered [signal], or null for any other. */
internal fun requestForSignal(signal: Int): ShutdownRequest? =
    ShutdownRequest.entries.firstOrNull { it.signal == signal }

/** Why [onShutdownRequest] or [stopOnShutdownRequest] installed nothing. */
public sealed interface ShutdownError : ResultError {
    /** A handler or a stop is already installed in this process. */
    public data object AlreadyInstalled : ShutdownError

    /** [exitCode] is outside 0..255, the codes a process can exit with. */
    public data class ExitCodeOutOfRange(val exitCode: Int) : ShutdownError

    /** The JVM is already shutting down, so it would run no handler and record no request. */
    public data object AlreadyShuttingDown : ShutdownError

    /** No shutdown request reaches a program here: a browser, WASI, or an Android, iOS, tvOS or watchOS app. */
    public data object Unsupported : ShutdownError

    /**
     * This JVM lacks [module], which shutdown requests are read through, as a jlink or jpackage image built without
     * `jdk.unsupported` does. Add it to the image to handle them.
     */
    public data class MissingModule(val module: String) : ShutdownError

    /**
     * The JVM keeps [requests] for itself, as it does when started with `-Xrs`: all three, or on Windows, which has no
     * SIGHUP, [ShutdownRequest.Interrupt] and [ShutdownRequest.Terminate].
     */
    public data class Reserved(val requests: Set<ShutdownRequest>) : ShutdownError

    /** The system ran out of file descriptors, threads or memory. */
    public data object OutOfResources : ShutdownError

    /** The system refused for another reason. [code] is its `errno`, or `GetLastError` on Windows. */
    public data class System(val code: Int) : ShutdownError
}

private val installation = Installation(::installShutdownHandler, ::installShutdownStop)

/**
 * Installs [handler] for this process's shutdown requests: Ctrl-C, SIGTERM and SIGHUP.
 *
 * ```kotlin
 * fun main() {
 *     val server = startServer()
 *     onShutdownRequest { server.stop() }
 *         .onError { println("shutdown requests are not handled: $it") }
 *     server.awaitTermination()
 * }
 * ```
 *
 * A request that was ignored when the program started stays ignored, so a program started with `nohup` keeps
 * running when its terminal closes. On Windows only Ctrl-C can be switched off at start, by `start /b`, a new process
 * group or `SetConsoleCtrlHandler(NULL, TRUE)`, and it then stays off. Ctrl-Break and a console window closing cannot
 * be switched off, and always arrive as the request [ShutdownRequest] names for them. Node on Linux and macOS cannot
 * see what was ignored and handles every request.
 *
 * A second request of any kind, while [handler] runs or the process is exiting, ends the process at once, as that
 * request would without a handler. On Windows a console window closing leaves [handler] about 5 seconds before the
 * system ends the process, as [ShutdownRequest.Hangup] says.
 *
 * Without a handler a request ends a native process and Node by its signal, so its parent sees a death by that signal,
 * and the JVM and Windows exit with its [ShutdownRequest.exitCode]. kern ends the process the same way unless you pass
 * [exitCode]. For a code that depends on how the cleanup went, use [exitOnShutdownRequest].
 *
 * @param exitCode the code the process exits with when [handler] returns, in 0..255. Pass 0 for a service manager
 *   that counts 143 as a failure. A handler that throws, and a second request, still end the process as the request
 *   would without a handler.
 * @param handler runs once, for the first request, on a thread of its own (on Node, on its event loop) rather than
 *   inside a signal handler. When it returns, the process exits with [exitCode], or without one ends as the request
 *   would, running shutdown hooks on the JVM and natively the `atexit` handlers registered after this call. A throw
 *   from this block is not caught: it is reported as an uncaught exception, and the process ends as the request would.
 *   If `main` returns or exits meanwhile, the process still waits for [handler] and then ends as it decides, on the
 *   JVM and Linux. On the JVM it also waits when `main` throws; natively a throw escaping `main` ends the process
 *   as Kotlin/Native does, at once. Do not call `exitProcess` in [handler]: natively that hangs when `main` has
 *   returned or is exiting, and on the JVM, when `main` is exiting at the same time, that call leaves `main`'s code.
 * @return success once installed, or why nothing was installed, [ShutdownError.ExitCodeOutOfRange] and on the JVM
 *   [ShutdownError.AlreadyShuttingDown] among them. Only a successful call makes later calls answer
 *   [ShutdownError.AlreadyInstalled].
 */
public fun onShutdownRequest(
    exitCode: Int? = null,
    handler: (ShutdownRequest) -> Unit,
): EmptyResult<ShutdownError> = installation.install(exitCode, handler)

/**
 * Installs [handler] as [onShutdownRequest] does, and exits with the code [handler] returns. For a code that is known
 * only once the cleanup is done:
 *
 * ```kotlin
 * exitOnShutdownRequest { if (server.stop()) 0 else 3 }
 *     .onError { println("shutdown requests are not handled: $it") }
 * ```
 *
 * @param handler runs as the one of [onShutdownRequest] does, and all that is said there holds. The code goes to the
 *   system as [exit] gives it: Linux and macOS keep its low 8 bits, so 300 ends with 44. When it throws, the process
 *   ends as the request would without a handler.
 * @return as [onShutdownRequest], whose one install per process it shares, but never
 *   [ShutdownError.ExitCodeOutOfRange].
 */
public fun exitOnShutdownRequest(handler: (ShutdownRequest) -> Int): EmptyResult<ShutdownError> =
    installation.installExiting(handler)

/**
 * Records the first shutdown request instead of running a handler: your code polls [ShutdownStop.requested] and
 * stops on its own.
 *
 * ```kotlin
 * fun main() {
 *     val stop = stopOnShutdownRequest().getOrNull()
 *     while (stop?.requested != true) processNextJob()
 * }
 * ```
 *
 * Under Node requests arrive on the event loop, so a loop that never yields never sees one: poll from asynchronous
 * code there.
 *
 * The process then ends when `main` returns or anything exits, with [exitCode], or without one as the first request
 * would without kern, as for [onShutdownRequest]. On the JVM a crash counts as an exit; natively a throw escaping
 * `main` ends the process as Kotlin/Native does, at once. Before a request it ends as it would without this call. A
 * second request ends the process at once, as it would without kern. Requests ignored at startup stay ignored, as for
 * [onShutdownRequest], which says what Windows lets a process ignore. On Windows a console window closing leaves
 * `main` about 5 seconds to finish, as [ShutdownRequest.Hangup] says.
 *
 * @param exitCode the code the process exits with after a request, in 0..255. Leave it null when a crash during
 *   cleanup must not look like success.
 * @return the [ShutdownStop] to poll, or why nothing was installed, with the same errors as [onShutdownRequest]. It
 *   shares [onShutdownRequest]'s one install per process: after either succeeded, both answer
 *   [ShutdownError.AlreadyInstalled].
 */
public fun stopOnShutdownRequest(exitCode: Int? = null): Result<ShutdownStop, ShutdownError> =
    installation.stop(exitCode)

/** What [stopOnShutdownRequest] recorded: whether a shutdown request has arrived, and which. */
public interface ShutdownStop {
    /** Whether a shutdown request has arrived. */
    public val requested: Boolean

    /** The first request, or null before one arrives. */
    public val request: ShutdownRequest?
}

/**
 * Where shutdown requests come from: [systemShutdownSource] in a program, and `FakeShutdownSource` from
 * `kern:process-test` in a test. Take one in code that installs a handler or a stop, so a test can send requests to
 * it.
 */
public interface ShutdownSource {
    /**
     * Installs [handler] as the top-level [com.fromwau.kern.process.onShutdownRequest] does. A throw from [handler] is
     * not caught: it is reported as an uncaught exception, and the process ends as the request would.
     */
    public fun onShutdownRequest(
        exitCode: Int? = null,
        handler: (ShutdownRequest) -> Unit,
    ): EmptyResult<ShutdownError>

    /**
     * Installs [handler], which returns the exit code, as the top-level
     * [com.fromwau.kern.process.exitOnShutdownRequest] does.
     */
    public fun exitOnShutdownRequest(handler: (ShutdownRequest) -> Int): EmptyResult<ShutdownError>

    /** Records the first request as the top-level [com.fromwau.kern.process.stopOnShutdownRequest] does. */
    public fun stopOnShutdownRequest(exitCode: Int? = null): Result<ShutdownStop, ShutdownError>
}

/** The process's own shutdown requests, the ones the top-level functions use. */
public fun systemShutdownSource(): ShutdownSource = systemSource

private val systemSource: ShutdownSource = object : ShutdownSource {
    override fun onShutdownRequest(
        exitCode: Int?,
        handler: (ShutdownRequest) -> Unit,
    ): EmptyResult<ShutdownError> = com.fromwau.kern.process.onShutdownRequest(exitCode, handler)

    override fun exitOnShutdownRequest(handler: (ShutdownRequest) -> Int): EmptyResult<ShutdownError> =
        com.fromwau.kern.process.exitOnShutdownRequest(handler)

    override fun stopOnShutdownRequest(exitCode: Int?): Result<ShutdownStop, ShutdownError> =
        com.fromwau.kern.process.stopOnShutdownRequest(exitCode)
}

/**
 * Installs one handler or stop per process through [installHandler] or [installStop]; [onWait] runs while another
 * call is installing. What a handler throws goes to [report], as if it escaped a thread.
 */
internal class Installation(
    private val installHandler: (onRequest: (ShutdownRequest) -> Int?) -> EmptyResult<ShutdownError>,
    private val installStop: (exitCode: Int?) -> Result<ShutdownStop, ShutdownError>,
    private val onWait: () -> Unit = {},
    private val report: (Throwable) -> Unit = ::reportUncaught,
) {
    private enum class State {
        Idle,
        Installing,
        Installed,
    }

    private val state = AtomicReference(State.Idle)

    fun install(
        exitCode: Int?,
        handler: (ShutdownRequest) -> Unit,
    ): EmptyResult<ShutdownError> = guarded(exitCode) {
        installHandler { request ->
            exitCodeOf {
                handler(request)
                exitCode
            }
        }
    }

    fun installExiting(handler: (ShutdownRequest) -> Int): EmptyResult<ShutdownError> = guarded(exitCode = null) {
        installHandler { request -> exitCodeOf { handler(request) } }
    }

    fun stop(exitCode: Int?): Result<ShutdownStop, ShutdownError> = guarded(exitCode) { installStop(exitCode) }

    /** What [handling] gives, or null, to end as the request does, when it throws. */
    private fun exitCodeOf(handling: () -> Int?): Int? = try {
        handling()
    } catch (e: Throwable) {
        report(e)
        null
    }

    private fun <T> guarded(
        exitCode: Int?,
        installPlatform: () -> Result<T, ShutdownError>,
    ): Result<T, ShutdownError> {
        if (exitCode != null && exitCode !in 0..255) return Err(ShutdownError.ExitCodeOutOfRange(exitCode))
        // An install under way may still fail, which would make AlreadyInstalled a lie, so wait for its outcome.
        while (!state.compareAndSet(expectedValue = State.Idle, newValue = State.Installing)) {
            if (state.load() == State.Installed) return Err(ShutdownError.AlreadyInstalled)
            onWait()
        }
        var result: Result<T, ShutdownError>? = null
        try {
            result = installPlatform()
            return result
        } finally {
            state.store(if (result is Result.Success) State.Installed else State.Idle)
        }
    }
}

/**
 * Installs every request handler or none: [onRequest] runs for the first request, and the platform then exits with the
 * code it returns, or ends as the unhandled request would when it returns null: natively and on Node by the request's
 * signal, elsewhere with its [ShutdownRequest.exitCode].
 */
internal expect fun installShutdownHandler(onRequest: (ShutdownRequest) -> Int?): EmptyResult<ShutdownError>

/**
 * Installs every request handler or none, recording the first request: a later exit uses [exitCode], or without one
 * ends as the unhandled request would.
 */
internal expect fun installShutdownStop(exitCode: Int?): Result<ShutdownStop, ShutdownError>
