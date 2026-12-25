@file:OptIn(ExperimentalAtomicApi::class, ExperimentalForeignApi::class)

package com.fromwau.kern.process

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.process.win32.kern_process_SetConsoleCtrlHandler
import com.fromwau.kern.process.win32.kern_process_lastError
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.system.exitProcess
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.staticCFunction
import platform.posix._exit
import platform.posix.atexit
import platform.windows.CTRL_BREAK_EVENT
import platform.windows.CTRL_CLOSE_EVENT
import platform.windows.CTRL_C_EVENT
import platform.windows.CTRL_SHUTDOWN_EVENT
import platform.windows.DWORD
import platform.windows.FALSE
import platform.windows.INFINITE
import platform.windows.Sleep
import platform.windows.TRUE
import platform.windows.WINBOOL

private val handler = AtomicReference<((ShutdownRequest) -> Int?)?>(null)
private val requested = AtomicBoolean(false)
private val stop = AtomicReference<RecordedStop?>(null)
private val exitHookAdded = AtomicBoolean(false)

/**
 * Console control events: Ctrl-C and Ctrl-Break are [ShutdownRequest.Interrupt], closing the console
 * [ShutdownRequest.Hangup], and the system shutting down, as `docker stop` tells a Windows container, is
 * [ShutdownRequest.Terminate].
 */
internal actual fun installShutdownHandler(onRequest: (ShutdownRequest) -> Int?): EmptyResult<ShutdownError> {
    handler.store(onRequest)
    if (kern_process_SetConsoleCtrlHandler(staticCFunction(::onControlEvent), TRUE) == FALSE) {
        return Err(consoleHandlerError())
    }
    return Ok(Unit)
}

private fun consoleHandlerError(): ShutdownError =
    kern_process_lastError().let { shutdownErrorOf(SystemCause.ofWindowsError(it), it.toInt()) }

internal fun requestFor(event: DWORD): ShutdownRequest? = when (event.toInt()) {
    CTRL_C_EVENT, CTRL_BREAK_EVENT -> ShutdownRequest.Interrupt
    CTRL_CLOSE_EVENT -> ShutdownRequest.Hangup
    CTRL_SHUTDOWN_EVENT -> ShutdownRequest.Terminate
    // A logoff reaches only services, which run on.
    else -> null
}

/** Windows calls this on a thread it starts for each event, so the handler may block and Kotlin may run here. */
private fun onControlEvent(event: DWORD): WINBOOL {
    val request = requestFor(event) ?: return FALSE
    if (!requested.compareAndSet(expectedValue = false, newValue = true)) _exit(request.exitCode)
    // Escaping this C callback would abort the process; exitAfterHandler exits with the request's code even when the
    // handler, or reporting what it threw, throws.
    exitAfterHandler(request, checkNotNull(handler.load()), ::exitProcess)
    return TRUE
}

/**
 * Records the first console control event. Windows ends the process once the handler of a close or shutdown event
 * returns, so that handler blocks and lets `main` finish in the time Windows gives it: `SPI_GETHUNGAPPTIMEOUT`, 5000 ms
 * by default.
 */
internal actual fun installShutdownStop(exitCode: Int?): Result<ShutdownStop, ShutdownError> {
    val recorded = RecordedStop(exitCode)
    stop.store(recorded)
    // atexit runs each registration, so a second installation, after one that failed further on, adds none.
    val addsHook = exitHookAdded.compareAndSet(expectedValue = false, newValue = true)
    if (addsHook && atexit(staticCFunction(::endStopped)) != 0) {
        exitHookAdded.store(false)
        return Err(ShutdownError.OutOfResources)
    }
    if (kern_process_SetConsoleCtrlHandler(staticCFunction(::onStopControlEvent), TRUE) == FALSE) {
        return Err(consoleHandlerError())
    }
    return Ok(recorded)
}

private fun onStopControlEvent(event: DWORD): WINBOOL {
    val request = requestFor(event) ?: return FALSE
    checkNotNull(stop.load()).onRequest(request)?.let(::_exit)
    if (request != ShutdownRequest.Interrupt) Sleep(INFINITE)
    return TRUE
}

private fun endStopped() {
    val recorded = stop.load() ?: return
    val request = recorded.request ?: return
    _exit(recorded.exitCodeFor(request))
}
