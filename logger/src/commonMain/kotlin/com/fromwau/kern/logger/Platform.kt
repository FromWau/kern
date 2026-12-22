package com.fromwau.kern.logger

import kotlinx.coroutines.CoroutineDispatcher
import kotlin.time.Duration

/** Writes one line about the logger's own failure where an operator looks first: standard error. */
internal expect fun reportToStandardError(message: String)

/** [reportToStandardError], with standard error failing losing this one line: there is nowhere left to report it. */
internal fun reportToStandardErrorOrDrop(message: String) {
    try {
        reportToStandardError(message)
    } catch (_: Throwable) {
    }
}

/**
 * Where one sink's calls run, one at a time. On JVM and native, on threads that may block and do not count against
 * the limit of `Dispatchers.IO`; on JS and Wasm, on the single thread.
 */
internal expect fun sinkDispatcher(): CoroutineDispatcher

/**
 * Runs [block] to completion on this thread, or returns null at once where a thread cannot wait (JS, Wasm). An
 * interrupt (JVM) cancels [block] and runs it again from its start, so it must end by a deadline fixed outside it and
 * not by a timeout of its own. The interrupt is set again once it has finished.
 */
internal expect fun <T> runBlockingOrNull(block: suspend () -> T): T?

/**
 * Runs [block] with the interrupt this thread arrived with put off (JVM), and sets it again after. An interrupt that
 * arrives meanwhile reaches [block]; with [keepThrown], one it ended by throwing is set again as well.
 */
internal expect fun <T> puttingOffInterrupt(keepThrown: Boolean, block: () -> T): T

/** The sink whose write is running on this thread, so an entry it logs is not sent back to it. */
internal expect var currentWriter: InstalledSink?

/** Whether this thread is inside a lock of a logger's, which a sink's worker may need to go on. */
internal expect var holdsLoggerLock: Boolean

/** Whether the calling thread can wait: never on JS and Wasm, nor while it is interrupted on the JVM. */
internal expect fun threadMayWait(): Boolean

/** The calling thread, for another to wake. */
internal expect fun currentParkableThread(): ParkableThread

internal interface ParkableThread {
    /** Blocks this thread, which must be the calling one, for at most [limit]. May return early for no reason. */
    fun park(limit: Duration)

    /** Ends the [park] running, or else the next one at once. */
    fun unpark()
}
