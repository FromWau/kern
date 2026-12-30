package com.fromwau.kern.logger

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlin.time.Duration
import kotlin.time.TimeMark

/** Writes [text] and a line break where an operator looks first: standard error. */
internal expect fun writeToStandardError(text: String)

/** Writes [message] about the logger's own failure to standard error, as [failureLines] gives it. */
internal fun reportToStandardError(message: String): Unit = writeToStandardError(failureLines(message))

/** [reportToStandardError], with standard error failing losing this one line: there is nowhere left to report it. */
internal fun reportToStandardErrorOrDrop(message: String) {
    try {
        reportToStandardError(message)
    } catch (_: Throwable) {
    }
}

/**
 * Where one sink's calls run, one at a time. On JVM and native, on threads that may block and hold up no other
 * dispatcher; on JS and Wasm, on the single thread.
 */
internal expect fun sinkDispatcher(): CoroutineDispatcher

/** A task that a [sinkDispatcher] tells when the thread running it ended, with none of its `catch` blocks run. */
internal interface WatchedTask : Runnable {
    fun died()
}

/** Whether a sink runs on another thread than its caller, which can then wait for it: not on JS and Wasm. */
internal expect val hasThreads: Boolean

/**
 * Runs [check] once whatever runs now has returned to the host, however it ended: on Wasm a full stack ends it with
 * neither `catch` nor `finally`. Only where there are no threads.
 */
internal expect fun afterThisTurn(check: () -> Unit)

/**
 * Blocks the calling thread until [isDone], which whoever makes it true follows with an unpark of [thread], or until
 * [limit]. An interrupt (JVM) does not end this and is set again after it.
 */
internal expect fun parkUntil(thread: ParkableThread, limit: TimeMark, isDone: () -> Boolean)

/**
 * Runs [wait] for at most [limit]. On Node.js that time keeps no program running: the backoff of a sink that fails for
 * ever would otherwise keep one from ever ending.
 */
internal expect suspend fun withinLimit(limit: Duration, wait: suspend () -> Unit)

/** Clears the interrupt of the calling thread (JVM), for [interruptAgain] to set later. False where there was none. */
internal expect fun takeInterrupt(): Boolean

/** Sets the interrupt that [takeInterrupt] cleared. */
internal expect fun interruptAgain()

/** Interrupts the calling thread (JVM) again if [thrown], caught here, took its interrupt, so its own code sees it. */
internal expect fun keepInterrupt(thrown: Throwable)

/** The calling thread, for another to wake. */
internal expect fun currentParkableThread(): ParkableThread

internal interface ParkableThread {
    /** Blocks this thread, which must be the calling one, for at most [limit]. May return early for no reason. */
    fun park(limit: Duration)

    /** Ends the [park] running, or else the next one at once. */
    fun unpark()
}
