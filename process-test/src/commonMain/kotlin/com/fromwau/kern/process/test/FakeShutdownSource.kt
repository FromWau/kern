@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.process.test

import com.fromwau.kern.process.ShutdownError
import com.fromwau.kern.process.ShutdownRequest
import com.fromwau.kern.process.ShutdownSource
import com.fromwau.kern.process.ShutdownStop
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.map
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * Shutdown requests a test sends itself. Nothing exits: [request] runs the installed handler on the calling thread,
 * or sets the installed stop, and records the exit code the process would have ended with.
 *
 * ```kotlin
 * val source = FakeShutdownSource()
 * val server = Server(source)        // installs its handler through source.onShutdownRequest
 * source.request(ShutdownRequest.Terminate)
 * assertTrue(server.stopped)
 * assertEquals(143, source.exitCode)
 * ```
 *
 * Install before sending requests: a request with no handler installed counts as the process ending, so a handler
 * installed after it never runs. The handler runs synchronously on the thread calling [request], so a handler that
 * waits for something that thread must do deadlocks; a stop cannot. The fake cannot end a handler early: after a
 * second request the rest of the handler still runs, and only [exitCode] shows that a real process would have ended
 * there. A handler that calls `exitProcess` still ends the process, which in a test is the test run itself.
 */
public class FakeShutdownSource : ShutdownSource {
    private val installation = AtomicReference<Installation?>(null)
    private val nextFailure = AtomicReference<ShutdownError?>(null)
    private val requested = AtomicBoolean(false)
    private val exit = AtomicReference<Exit?>(null)

    /** Whether a handler or a stop is installed. */
    public val installed: Boolean get() = installation.load() != null

    /**
     * The code the process would have exited with: null until a request arrives, then the `exitCode` given at install
     * or returned by the handler, or without one the request's [ShutdownRequest.exitCode]. A handler that throws leaves the request's own code, as
     * the real one does. A later request replaces it with its own code, as a second request ends the process with
     * that code.
     */
    public val exitCode: Int? get() = exit.load()?.code

    /**
     * Installs [handler], or answers as the real one does: [ShutdownError.ExitCodeOutOfRange] for an [exitCode] outside
     * 0..255, [ShutdownError.AlreadyInstalled] after a handler or a stop was installed, or else the error [failWith] set.
     * A throw from [handler] is not caught: [request] sets [exitCode] as for any handler that throws, then rethrows it
     * unchanged.
     */
    override fun onShutdownRequest(
        exitCode: Int?,
        handler: (ShutdownRequest) -> Unit,
    ): EmptyResult<ShutdownError> = install(
        Installation(exitCode) { request ->
            handler(request)
            null
        },
    )

    /**
     * Installs [handler], or answers as [onShutdownRequest] does. [exitCode] is what [handler] returned, as it returned
     * it, though Linux and macOS keep only the low 8 bits. While it runs, [exitCode] is the request's own.
     */
    override fun exitOnShutdownRequest(handler: (ShutdownRequest) -> Int): EmptyResult<ShutdownError> =
        install(Installation(exitCode = null, handler))

    /**
     * Installs a stop that [request] sets, or answers as [onShutdownRequest] does.
     */
    override fun stopOnShutdownRequest(exitCode: Int?): Result<ShutdownStop, ShutdownError> {
        val stop = FakeStop()
        val installing = Installation(exitCode) { request ->
            stop.received.store(request)
            null
        }
        return install(installing).map { stop }
    }

    private fun install(installing: Installation): EmptyResult<ShutdownError> {
        val exitCode = installing.exitCode
        if (exitCode != null && exitCode !in 0..255) return Err(ShutdownError.ExitCodeOutOfRange(exitCode))
        if (installed) return Err(ShutdownError.AlreadyInstalled)
        nextFailure.exchange(null)?.let { return Err(it) }
        return if (installation.compareAndSet(null, installing)) Ok(Unit) else Err(ShutdownError.AlreadyInstalled)
    }

    /**
     * Makes the next install that is not [ShutdownError.AlreadyInstalled] return
     * [error] and install nothing; the call after it installs as usual.
     */
    public fun failWith(error: ShutdownError) {
        nextFailure.store(error)
    }

    /**
     * Sends [request]: the first one runs the installed handler on the calling thread, or sets the installed stop. Any
     * later one, like one sent with nothing installed, only records its exit code, as the process would end at once.
     * What the handler throws reaches the caller unchanged, once [exitCode] is set.
     */
    public fun request(request: ShutdownRequest) {
        if (!requested.compareAndSet(expectedValue = false, newValue = true)) {
            exit.store(Exit(request.exitCode))
            return
        }
        val installation = installation.load()
        val own = Exit(installation?.exitCode ?: request.exitCode)
        // Never over the code of a later request, which may be here already.
        val _ = exit.compareAndSet(null, own)
        try {
            val returned = installation?.onRequest?.invoke(request)
            if (returned != null) {
                val _ = exit.compareAndSet(own, Exit(returned))
            }
        } catch (e: Throwable) {
            val _ = exit.compareAndSet(own, Exit(request.exitCode))
            throw e
        }
    }

    /** The one handler or stop of this source, the code it was installed with, and what returns a later one. */
    private class Installation(
        val exitCode: Int?,
        val onRequest: (ShutdownRequest) -> Int?,
    )

    /** An object of its own for each request, so that one can tell whether the code is still the one it set. */
    private class Exit(val code: Int)

    private class FakeStop : ShutdownStop {
        val received = AtomicReference<ShutdownRequest?>(null)

        override val request: ShutdownRequest? get() = received.load()

        override val requested: Boolean get() = request != null
    }
}
