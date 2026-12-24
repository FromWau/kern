package com.fromwau.kern.logger

import kotlinx.coroutines.CoroutineDispatcher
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
 * Where one sink's calls run, one at a time. On JVM and native, on threads that may block and do not count against
 * the limit of `Dispatchers.IO`; on JS and Wasm, on the single thread.
 */
internal expect fun sinkDispatcher(): CoroutineDispatcher

/** Whether a sink runs on another thread than its caller, which can then wait for it: not on JS and Wasm. */
internal expect val hasThreads: Boolean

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

/**
 * Adds one to the entries this sink lost on a stack with no room for a call, so it makes none. On the JVM and Android
 * it holds a monitor, which is entered by an instruction, or adds to a field without one where the monitor has no room
 * either. On JS it uses a field of JavaScript's own, as a Kotlin
 * property is read and written by calls outside its class. Elsewhere it is a plain field that no full stack gets to:
 * one ends a Kotlin/Native process and passes every `catch` on Wasm.
 */
internal expect inline fun InstalledSink.addWithoutRoom()

/** How many times [addWithoutRoom] added one. */
internal expect inline fun InstalledSink.addedWithoutRoom(): Int

/** The sink whose write is running on this thread, so an entry it logs is not sent back to it. */
internal expect var currentWriter: InstalledSink?

/** Whether this thread runs an app's [LoggerConfig.onReport]. */
internal expect var isReporting: Boolean

/** The innermost run of a [TaggedLogger.fields] block on this thread; null outside of one. */
internal expect var fieldsRun: FieldsRun?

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
