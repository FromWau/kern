package com.fromwau.kern.crash.screen

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** How long the app's shutdown hooks get, less than a restarted app waits for this process. */
private val SHUTDOWN_LIMIT = 4.seconds

/** A thread of this module's. They run only after a throw, so what is thrown or passed on there is being handled. */
internal class CrashThread(
    name: String,
    block: () -> Unit,
) : Thread(block, name)

/** A thread that runs [block], not started. Left unset, its daemon flag would be that of the thread that makes it. */
internal fun newThread(
    name: String,
    keepsProcess: Boolean,
    block: () -> Unit,
): Thread = CrashThread(name, block).apply { isDaemon = !keepsProcess }

/**
 * Runs [block] on a thread of its own and waits for it for at most [limit], after which it is left running. What it
 * throws goes nowhere. Without the memory for a thread it runs on this one, with no limit.
 *
 * @return whether [block] came to its end in time.
 */
internal fun within(
    limit: Duration,
    block: () -> Unit,
): Boolean {
    val hasEnded = AtomicBoolean()
    val attempt = {
        try {
            block()
            hasEnded.set(true)
        } catch (_: Throwable) {
            // A throw that left this thread would be one more crash to handle.
        }
    }
    try {
        val worker = newThread("kern crash step", keepsProcess = false, attempt)
        worker.start()
        worker.join(limit.inWholeMilliseconds)
    } catch (_: OutOfMemoryError) {
        attempt()
    }
    return hasEnded.get()
}

/** Ends the process with [status], through the app's shutdown hooks as long as those end in time. */
internal fun endProcess(status: Int) {
    try {
        newThread("kern crash end", keepsProcess = false) {
            Thread.sleep(SHUTDOWN_LIMIT.inWholeMilliseconds)
            Runtime.getRuntime().halt(status)
        }.start()
        exitProcess(status)
    } catch (_: Throwable) {
        Runtime.getRuntime().halt(status)
    }
}
