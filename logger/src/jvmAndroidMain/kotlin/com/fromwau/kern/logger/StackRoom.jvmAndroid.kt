package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok

/** At 700, making the first logger from a stack that had just overflowed still broke its classes for good. */
private const val FIRST_LOGGER_DEPTH = 1000

/** The first entry loads fewer classes: it takes 30 KB on the JVM, and this is 50 KB or more. */
private const val FIRST_ENTRY_DEPTH = 500

/** At 500, the first stack trace printed could still break a class of the JDK's for good. */
private const val FIRST_THROW_DEPTH = 1000

private const val RENDERING_DEPTH = 1500

/** Room to start a thread. */
private const val THREAD_DEPTH = 100

/**
 * What [useLoggerOnce] loads keeps 1.2 MB of the heap on JDK 17 and 25. The rest is for threads that go on filling the
 * heap meanwhile: with 2 MB they broke a class for good in one run of ten, with 4 MB in one of a hundred.
 */
private const val LOADING_HEAP = 4 * 1024 * 1024

private const val LOADING_STACK = 1024 * 1024L

/** Loading takes a tenth of a second on an idle machine. */
private const val LOADING_MILLIS = 5_000L

internal actual val overflowThrows: Boolean get() = true

@Volatile
private var loading: LoadingThread? = null

// A field, or the compiler could leave out an array that nothing reads.
@Volatile
private var heapRoom: ByteArray? = null

internal actual fun makeRoomForLog(): Unit = loadIfShortOf(FIRST_LOGGER_DEPTH, needsLog = true)

internal actual fun makeRoomForLogger() {
    loadIfShortOf(FIRST_LOGGER_DEPTH, needsLog = false)
    // No logger loads it on Android, and no check can come before it once your code names a format.
    val _ = LogFormat.Companion
}

internal actual fun makeRoomForEntry(): Unit = loadIfShortOf(FIRST_ENTRY_DEPTH, needsLog = false)

internal actual fun makeRoomForThrow(): Unit = loadIfShortOf(FIRST_THROW_DEPTH, needsLog = false)

internal actual fun makeRoomForRendering(): Unit = loadIfShortOf(RENDERING_DEPTH, needsLog = false)

/**
 * Where the stack has fewer than [depth] levels left, has a thread with a stack of its own load everything and waits
 * for it. Throws when that thread cannot start or does not finish, as when it needs a class this thread is
 * initializing, and where the heap is full, which breaks a class for good as a full stack does.
 */
private fun loadIfShortOf(
    depth: Int,
    needsLog: Boolean,
) {
    try {
        requireStackRoom(depth)
        requireHeapRoom()
    } catch (e: StackOverflowError) {
        requireStackRoom(THREAD_DEPTH)
        requireHeapRoom()
        val thread = loading?.takeUnless { it.hasFailed } ?: LoadingThread().also {
            it.start()
            loading = it
        }
        if (!thread.finishes(needsLog)) throw e
    }
}

/** Fails here when the heap is nearly full, before a class begins to load. Another thread may still fill it then. */
private fun requireHeapRoom() {
    heapRoom = ByteArray(LOADING_HEAP)
    heapRoom = null
}

// Lambda-free up to its start, as the JVM can never link a lambda again whose first use ran out of stack.
private class LoadingThread : Thread(null, null, "kern-logger-loading", LOADING_STACK) {
    private val giveUpAt = System.nanoTime() + LOADING_MILLIS * 1_000_000

    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val monitor = Object()

    @Volatile
    private var hasLoadedLogger = false

    @Volatile
    private var hasLoadedLog = false

    @Volatile
    var hasFailed = false
        private set

    init {
        isDaemon = true
    }

    override fun run() {
        try {
            useLoggerOnce()
            tell { hasLoadedLogger = true }
            // Last, as a thread that waits for the above may be making it.
            val _ = Log
            tell { hasLoadedLog = true }
        } catch (_: Throwable) {
            tell { hasFailed = true }
        }
    }

    private inline fun tell(change: () -> Unit) = synchronized(monitor) {
        change()
        monitor.notifyAll()
    }

    /** Waits for the logger, or for [Log] too, until [LOADING_MILLIS] after this was made, however many calls wait. */
    fun finishes(needsLog: Boolean): Boolean {
        var interrupted = false
        synchronized(monitor) {
            while (!hasLoaded(needsLog) && !hasFailed) {
                val left = (giveUpAt - System.nanoTime()) / 1_000_000
                if (left <= 0) break
                try {
                    monitor.wait(left)
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
        }
        if (interrupted) currentThread().interrupt()
        return hasLoaded(needsLog)
    }

    private fun hasLoaded(needsLog: Boolean) = if (needsLog) hasLoadedLog else hasLoadedLogger
}

/** Logs a throwing message to a logger nobody sees, and renders it. */
private fun useLoggerOnce() {
    val unseen = Logger()
    unseen.report = {}
    val _ = unseen.configure { LoggerConfig(listOf(ConfiguredSink(LogSink("unseen") { _, _ -> Ok(Unit) }))) }
    unseen.tag("unseen").e { error("unseen") }
    val _ = unseen.close()
    renderSample()
}
