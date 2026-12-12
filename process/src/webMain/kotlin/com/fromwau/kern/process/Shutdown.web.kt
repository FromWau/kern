@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.process

import com.fromwau.kern.host.isNode
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import kotlin.js.ExperimentalWasmJsInterop

/**
 * Node's process signal events. A browser has no process to signal. The listener runs to `process.exit` on the event
 * loop, so no second request can arrive while it runs.
 */
internal actual fun installShutdownHandler(onRequest: (ShutdownRequest) -> Int?): EmptyResult<ShutdownError> {
    if (!isNode()) return Err(ShutdownError.Unsupported)
    for (request in ShutdownRequest.entries) {
        onProcessSignal("SIG${request.signalName}") { exitAfterHandler(request, onRequest, ::processExit) }
    }
    return Ok(Unit)
}

/** Node's process signal events, recorded; an `'exit'` listener sets the exit code once a request arrived. */
internal actual fun installShutdownStop(exitCode: Int?): Result<ShutdownStop, ShutdownError> {
    if (!isNode()) return Err(ShutdownError.Unsupported)
    val stop = RecordedStop(exitCode)
    for (request in ShutdownRequest.entries) {
        onProcessSignal("SIG${request.signalName}") {
            stop.onRequest(request)?.let(::processExit)
        }
    }
    onProcessExit {
        stop.exitCodeAtExit()?.let(::setProcessExitCode)
    }
    return Ok(stop)
}

private fun onProcessSignal(name: String, listener: () -> Unit): Unit = js("{ process.on(name, listener); }")

internal fun processExit(code: Int): Unit = js("process.exit(code)")

private fun onProcessExit(listener: () -> Unit): Unit = js("{ process.on('exit', listener); }")

private fun setProcessExitCode(code: Int): Unit = js("{ process.exitCode = code; }")
