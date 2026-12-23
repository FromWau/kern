package com.fromwau.kern.logger

/** At 700, making the first logger from a stack that had just overflowed still broke its classes for good. */
private const val FIRST_LOGGER_DEPTH = 1000

/** The first entry loads fewer classes: it takes 30 KB on the JVM, and this is 50 KB or more. */
private const val FIRST_ENTRY_DEPTH = 500

/** At 500, the first stack trace printed could still break a class of the JDK's for good. */
private const val FIRST_THROW_DEPTH = 1000

private const val RENDERING_DEPTH = 1500

/**
 * What [useEverythingOnce] loads keeps 2 MB of the heap. The rest is for what it lets go of, and for threads that go
 * on filling the heap meanwhile: with 4 MB it broke a class for good in one run of fifty.
 */
private const val LOADING_HEAP = 8 * 1024 * 1024

private const val LOADING_STACK = 1024 * 1024L

/** Loading takes a quarter of a second in a new JVM. */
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
    loadAll()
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
        requireHeapRoom()
        // No check for the little room this takes: this thread initializes no class here that an overflow could break.
        if (!loadingThread(needsLog).finishes(needsLog)) throw e
    }
}

/**
 * Has a thread load everything while there is memory, and waits for it. What cannot be loaded now is loaded as it is
 * needed.
 */
private fun loadAll() {
    if (Thread.currentThread() is LoadingThread) return
    try {
        val _ = loadingThread(needsLog = false).finishes(needsLog = false)
    } catch (_: Throwable) {
        // No thread to be had.
    }
}

/** Fails here when the heap is nearly full, before a class begins to load. Another thread may still fill it then. */
private fun requireHeapRoom() {
    heapRoom = ByteArray(LOADING_HEAP)
    heapRoom = null
}

/** The thread that loads everything, and with [needsLog] makes [Log] too. */
@Synchronized
private fun loadingThread(needsLog: Boolean): LoadingThread =
    loading?.takeUnless { it.hasFailed || needsLog && !it.makesLog } ?: LoadingThread(needsLog).also {
        it.start()
        loading = it
    }

// Lambda-free up to its start, as the JVM can never link a lambda again whose first use ran out of stack.
private class LoadingThread(
    val makesLog: Boolean,
) : Thread(null, null, "kern-logger-loading", LOADING_STACK) {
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
            useEverythingOnce()
            tell { hasLoadedLogger = true }
            // Last, as a thread that waits for the above may be making it.
            if (makesLog) {
                val _ = Log
                tell { hasLoadedLog = true }
            }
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
