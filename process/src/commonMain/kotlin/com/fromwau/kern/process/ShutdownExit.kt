@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.process

import com.fromwau.kern.host.SystemCause
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/** Runs [onRequest] and then [exit]s with its code, or with the request's own when it returns null or throws. */
internal fun exitAfterHandler(
    request: ShutdownRequest,
    onRequest: (ShutdownRequest) -> Int?,
    exit: (Int) -> Unit,
) = endAfterHandler(request, onRequest) { exitCode -> exit(exitCode ?: request.exitCode) }

/** Runs [onRequest] and then [end]s with its code, or with null, to end as the request does, when it gives none. */
internal fun endAfterHandler(
    request: ShutdownRequest,
    onRequest: (ShutdownRequest) -> Int?,
    end: (Int?) -> Unit,
) {
    var exitCode: Int? = null
    try {
        exitCode = onRequest(request)
    } finally {
        end(exitCode)
    }
}

/** A stop that records the first request; a later one ends the process at once with its own code. */
internal class RecordedStop(private val exitCode: Int?) : ShutdownStop {
    private val first = AtomicReference<ShutdownRequest?>(null)
    private val laterRequest = AtomicBoolean(false)

    override val request: ShutdownRequest? get() = first.load()

    override val requested: Boolean get() = request != null

    /** Records the first request and returns null, or returns the code a later request exits with at once. */
    fun onRequest(request: ShutdownRequest): Int? {
        if (first.compareAndSet(expectedValue = null, newValue = request)) return null
        laterRequest.store(true)
        return request.exitCode
    }

    /** The code the process ends with after [request], the first one. */
    fun exitCodeFor(request: ShutdownRequest): Int = exitCode ?: request.exitCode

    /** The code to set as the process exits, or null to leave the exit's own. */
    fun exitCodeAtExit(): Int? = if (laterRequest.load()) null else request?.let(::exitCodeFor)
}

/** The error for the system's [errno] from a failed install, which starts a thread and opens a pipe. */
internal fun shutdownErrorOf(errno: Int): ShutdownError = shutdownErrorOf(SystemCause.ofStartErrno(errno), errno)

/** The error for an install the system refused for [cause], with its own [code]. */
internal fun shutdownErrorOf(cause: SystemCause, code: Int): ShutdownError = when (cause) {
    SystemCause.TooManyOpenFiles, SystemCause.NoResources -> ShutdownError.OutOfResources
    else -> ShutdownError.System(code)
}
