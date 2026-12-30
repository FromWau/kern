@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * The process-wide logger, starting with one [PlatformSink]. Change its sinks with [Logger.configure].
 *
 * Use it once as your program starts, such as to configure it. Its first use throws when the stack or the memory is
 * full, and on the JVM a class that first loads just then can stay broken until the process ends.
 */
public val Log: Logger
    get() = (if (hasMadeLog) MakingLog.made.load() else null) ?: makeLog()

// Read before [MakingLog], which would otherwise load on the stack of whoever first names [Log]. Without an
// initializer: one that failed on a full stack or heap would break this file for good, and Log with it. Another thread
// that sees this too late only comes by [makeLog].
private var hasMadeLog = false

/**
 * Makes [Log], outside any initializer, so that after a try that failed the next use makes another. No lock is held
 * meanwhile: of several threads that make one, the first to finish wins, and the others' is never used.
 */
private fun makeLog(): Logger {
    val made = Logger()
    val _ = MakingLog.made.compareAndSet(null, made)
    hasMadeLog = true
    return MakingLog.made.load() ?: made
}

/** Apart from the file, which a failure to load this would break for good. */
internal object MakingLog {
    val made = AtomicReference<Logger?>(null)
}
