@file:OptIn(ExperimentalAtomicApi::class, ExperimentalForeignApi::class)

package com.fromwau.kern.process

import com.fromwau.kern.process.signals.kern_process_handler_returned
import com.fromwau.kern.process.signals.kern_process_install
import com.fromwau.kern.process.signals.kern_process_install_stop
import com.fromwau.kern.process.signals.kern_process_request_signal
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.map
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.system.exitProcess
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.staticCFunction
import platform.posix.EAGAIN
import platform.posix.EMFILE
import platform.posix.ENFILE
import platform.posix.ENOMEM

private val handler = AtomicReference<((ShutdownRequest) -> Int?)?>(null)

internal actual fun installShutdownHandler(onRequest: (ShutdownRequest) -> Int?): EmptyResult<ShutdownError> {
    handler.store(onRequest)
    return installed(kern_process_install(staticCFunction(::onSignal)))
}

internal actual fun installShutdownStop(exitCode: Int?): Result<ShutdownStop, ShutdownError> =
    installed(kern_process_install_stop(exitCode ?: -1)).map { SignalStop }

private object SignalStop : ShutdownStop {
    override val requested: Boolean get() = kern_process_request_signal() != 0
    override val request: ShutdownRequest? get() = requestFor(kern_process_request_signal())
}

/** Maps the C install's errno to its result. */
private fun installed(failure: Int): EmptyResult<ShutdownError> = when (failure) {
    0 -> Ok(Unit)
    EMFILE, ENFILE, EAGAIN, ENOMEM -> Err(ShutdownError.OutOfResources)
    else -> Err(ShutdownError.System(failure))
}

/** The request whose signal is numbered [signal], or null for any other. */
internal fun requestFor(signal: Int): ShutdownRequest? = ShutdownRequest.entries.firstOrNull { it.signal == signal }

/** Runs on the C reader thread, outside any signal handler, for the first request only. */
private fun onSignal(signal: Int) {
    val request = requestFor(signal) ?: error("no shutdown request for signal $signal")
    // Only reporting what the handler threw can throw here. Escaping this C callback would abort the process, so the
    // failure ends it by the request's signal instead, as a handler that throws does.
    val exitCode = try {
        checkNotNull(handler.load())(request)
    } catch (_: Throwable) {
        null
    }
    // An exit that is already waiting for the handler ends the process itself. Without an exit code, kern's atexit
    // hook ends this exit by the request's signal once the hooks registered after it have run.
    if (kern_process_handler_returned(exitCode ?: -1) == 0) exitProcess(exitCode ?: request.exitCode)
}
