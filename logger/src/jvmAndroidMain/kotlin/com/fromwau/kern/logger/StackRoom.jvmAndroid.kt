package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok

/** At 700, making the first logger from a stack that had just overflowed still broke its classes for good. */
private const val FIRST_LOGGER_DEPTH = 1000

/** The first entry and the first throw load fewer classes: they take 30 KB on the JVM, and this is 50 KB or more. */
private const val FIRST_ENTRY_DEPTH = 500

/** Room to start a thread. */
private const val THREAD_DEPTH = 100

private const val LOADING_STACK = 1024 * 1024L

/** Loading takes a tenth of a second on an idle machine. */
private const val LOADING_MILLIS = 5_000L

internal actual val overflowThrows: Boolean get() = true

private var hasMadeLogger = false
private var hasLogged = false
private var hasReportedThrow = false

@Volatile
private var loading: LoadingThread? = null

internal actual fun requireRoomForFirstLogger() {
    if (hasMadeLogger || isLoading()) return
    loadIfShortOf(FIRST_LOGGER_DEPTH)
    hasMadeLogger = true
}

internal actual fun requireRoomForFirstEntry() {
    if (hasLogged || isLoading()) return
    loadIfShortOf(FIRST_ENTRY_DEPTH)
    hasLogged = true
}

internal actual fun requireRoomForFirstThrow() {
    if (hasReportedThrow || isLoading()) return
    loadIfShortOf(FIRST_ENTRY_DEPTH)
    hasReportedThrow = true
}

/** The loading thread has the room, and must not say so for others before it is done. */
private fun isLoading() = Thread.currentThread() is LoadingThread

/**
 * Where the stack has fewer than [depth] levels left, has a thread with a stack of its own load everything and waits for
 * it. Throws when that thread cannot start or does not finish, as when it needs a class this thread is initializing.
 */
private fun loadIfShortOf(depth: Int) {
    try {
        requireStackRoom(depth)
    } catch (e: StackOverflowError) {
        requireStackRoom(THREAD_DEPTH)
        val thread = loading?.takeUnless { it.hasFailed } ?: LoadingThread().also {
            it.start()
            loading = it
        }
        if (!thread.finishes()) throw e
    }
}

// Lambda-free up to its start, as the JVM can never link a lambda again whose first use ran out of stack.
private class LoadingThread : Thread(null, null, "kern-logger-loading", LOADING_STACK) {
    private val giveUpAt = System.nanoTime() + LOADING_MILLIS * 1_000_000

    @Volatile
    private var isDone = false

    @Volatile
    var hasFailed = false
        private set

    init {
        isDaemon = true
    }

    override fun run() {
        try {
            useEverythingOnce()
            isDone = true
        } catch (_: Throwable) {
            hasFailed = true
        }
    }

    /** Waits until everything is loaded, or until [LOADING_MILLIS] after this was made, however many calls wait. */
    fun finishes(): Boolean {
        var interrupted = false
        while (!isDone && !hasFailed) {
            val left = (giveUpAt - System.nanoTime()) / 1_000_000
            if (left <= 0) break
            try {
                join(left)
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) currentThread().interrupt()
        return isDone
    }
}

/** Makes [Log], then logs a throwing message to a logger nobody sees. */
private fun useEverythingOnce() {
    val _ = GlobalLog.logger
    val unseen = Logger()
    unseen.report = {}
    val _ = unseen.configure { LoggerConfig(listOf(ConfiguredSink(LogSink("unseen") { _, _ -> Ok(Unit) }))) }
    unseen.tag("unseen").e { error("unseen") }
    val _ = unseen.close()
}
