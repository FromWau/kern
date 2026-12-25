@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.process

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.host.isNode
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import kotlin.js.ExperimentalWasmJsInterop

/**
 * Node's process signal events. A browser has no process to signal. The listener runs to the end of the process on the
 * event loop, so no second request can arrive while it runs.
 */
internal actual fun installShutdownHandler(onRequest: (ShutdownRequest) -> Int?): EmptyResult<ShutdownError> {
    if (!isNode()) return Err(ShutdownError.Unsupported)
    onRequestSignal { request ->
        endAfterHandler(request, onRequest) { exitCode ->
            if (exitCode == null) exitBySignalOf(request) else processExit(exitCode)
        }
    }
    return Ok(Unit)
}

/** The stop [installShutdownStop] made, by which any exit ends the process once a request arrived. */
internal var installedStop: RecordedStop? = null
    private set

/** Node's process signal events, recorded; once one arrived, an `'exit'` listener decides how the process ends. */
internal actual fun installShutdownStop(exitCode: Int?): Result<ShutdownStop, ShutdownError> {
    if (!isNode()) return Err(ShutdownError.Unsupported)
    val stop = RecordedStop(exitCode)
    onRequestSignal { request ->
        when {
            stop.onRequest(request) != null -> endBySignalOf(request)
            // Added only now, so the exit listeners the program has already added run before the signal ends it.
            exitCode == null -> onProcessExit { endBySignalOf(request) }
            else -> onProcessExit { setProcessExitCode(exitCode) }
        }
    }
    installedStop = stop
    return Ok(stop)
}

private fun onRequestSignal(listener: (ShutdownRequest) -> Unit) {
    for (request in ShutdownRequest.entries) {
        for (signal in request.nodeSignals(hostOs)) onProcessSignal(signal) { listener(request) }
    }
}

/** The signals Node gives this request as on [os]: on Windows it names Ctrl-Break apart from Ctrl-C. */
internal fun ShutdownRequest.nodeSignals(os: HostOs): List<String> = listOfNotNull(
    "SIG$signalName",
    "SIGBREAK".takeIf { this == ShutdownRequest.Interrupt && os == HostOs.Windows },
)

/** Runs the program's exit listeners, then ends the process as [request] does without a listener. */
private fun exitBySignalOf(request: ShutdownRequest) {
    onProcessExit { endBySignalOf(request) }
    processExit(request.exitCode)
}

/** Ends the process at once as [request] does without a listener: by its signal, which Windows does not have. */
private fun endBySignalOf(request: ShutdownRequest) {
    if (hostOs == HostOs.Windows) endProcessNow(request.exitCode) else endBySignal("SIG${request.signalName}")
}

private fun onProcessSignal(name: String, listener: () -> Unit): Unit = js("{ process.on(name, listener); }")

internal fun processExit(code: Int): Unit = js("process.exit(code)")

private fun onProcessExit(listener: () -> Unit): Unit = js("{ process.on('exit', listener); }")

private fun setProcessExitCode(code: Int): Unit = js("{ process.exitCode = code; }")

private fun endProcessNow(code: Int): Unit = js("{ process.removeAllListeners('exit'); process.exit(code); }")

/**
 * Ends the process by [name] at its default: the last listener to go puts it back, and for a signal Node ignores, such
 * as SIGPIPE, one has to come first. Node leaves the terminal raw at such a death, and reading `stdin` may throw.
 */
internal fun endBySignal(name: String): Unit = js(
    """{
        try { if (process.stdin.isRaw) process.stdin.setRawMode(false); } catch (e) {}
        process.on(name, () => {});
        process.removeAllListeners(name);
        process.kill(process.pid, name);
    }""",
)
