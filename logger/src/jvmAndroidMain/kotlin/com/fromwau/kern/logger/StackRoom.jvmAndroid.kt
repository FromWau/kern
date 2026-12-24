package com.fromwau.kern.logger

import java.util.Arrays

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

/** How long a call that could load by itself waits. Loading takes a quarter of a second in a new JVM. */
private const val LOADING_MILLIS = 5_000L

/** How long a call that cannot load by itself waits between two looks at the loading, and the watch between its own. */
private const val LOOK_MILLIS = 1_000L

/**
 * After how many looks in a row that show no progress such a call gives up. Looks and not time, which goes on while
 * the whole process stands still, as one that was stopped or frozen does.
 */
private const val LOOKS = 5

internal actual fun isRoomChecked(depth: Int): Boolean = false

// Guarded by the lock of this file. No atomic anywhere in it: on JDK 17 the first one made on a full stack breaks its
// class for good, for the whole program.
private var loading: LoadingThread? = null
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
 * for it, however slow the machine is. Throws when that thread cannot start or stands still, as when it needs a class
 * this thread is initializing, and where the heap is full, which breaks a class for good as a full stack does.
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
        // No check for the room this takes: this thread initializes no class here that an overflow could break.
        if (!loadingThread(needsLog).finishes(needsLog, isNeeded = true)) throw e
    }
}

/**
 * Has a thread load everything while there is memory, and waits for it. What cannot be loaded now is loaded as it is
 * needed.
 */
private fun loadAll() {
    if (Thread.currentThread() is LoadingThread) return
    try {
        val _ = loadingThread(needsLog = false).finishes(needsLog = false, isNeeded = false)
    } catch (_: Throwable) {
        // No thread to be had.
    }
}

/** Fails here when the heap is nearly full, before a class begins to load. Another thread may still fill it then. */
private fun requireHeapRoom() {
    keep(ByteArray(LOADING_HEAP))
    keep(null)
}

/** Holds on to [room] until the next call: the compiler could leave out an array that nothing keeps. */
@Synchronized
private fun keep(room: ByteArray?) {
    heapRoom = room
}

/** The thread that loads everything, and with [needsLog] makes [Log] too. */
@Synchronized
private fun loadingThread(needsLog: Boolean): LoadingThread =
    loading?.takeUnless { it.hasFailed || needsLog && !it.makesLog } ?: LoadingThread(needsLog).also {
        it.start()
        try {
            // From here, as the loading may already wait for a lock this thread holds, and could then load no other
            // class.
            StandstillWatch(it).start()
        } catch (_: Throwable) {
            // The callers see no look from it, and wait for a few of their own.
        }
        loading = it
    }

// Lambda-free up to its start, as the JVM can never link a lambda again whose first use ran out of stack.
private class LoadingThread(
    val makesLog: Boolean,
) : Thread(null, null, "kern-logger-loading", LOADING_STACK) {
    private val giveUpAt = System.nanoTime() + LOADING_MILLIS * 1_000_000

    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val monitor = Object()

    // Guarded by monitor, as is everything below.
    private var hasLoadedLogger = false
    private var hasLoadedLog = false
    private var isBroken = false
    private var standsStill = false

    /** How often the watch has looked. */
    private var looks = 0

    /** What [looks] was when a caller gave up as the watch looked no more, so that later ones need not wait as long. */
    private var looksGivenUpAt = -1

    val hasFailed: Boolean
        get() = synchronized(monitor) { isBroken }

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
            tell { isBroken = true }
        }
    }

    /**
     * Looks at this thread's stack until it is done, and says so while the stack was the same in [LOOKS] looks.
     * A slow loading shows another stack at nearly every look, one that waits for a lock of its caller's never does.
     *
     * It may have to wait for that lock too, for a class it needs, so it holds no lock the callers need. They then see
     * no look from it.
     */
    fun watch() {
        var last: Array<StackTraceElement>? = null
        var same = 0
        while (!isOver) {
            sleep(LOOK_MILLIS)
            try {
                val now = stackTrace
                same = if (Arrays.equals(now, last)) same + 1 else 0
                last = now
                synchronized(monitor) {
                    standsStill = same >= LOOKS
                    looks++
                }
            } catch (_: Throwable) {
                // No look, as on a full heap. The next may succeed.
            }
        }
    }

    private val isOver: Boolean
        get() = synchronized(monitor) { isBroken || hasLoaded(makesLog) }

    private inline fun tell(change: () -> Unit) = synchronized(monitor) {
        change()
        monitor.notifyAll()
    }

    /**
     * Waits for the logger, or for [Log] too: where [isNeeded] until the loading stands still or [LOOKS] waits in a
     * row passed without a look from the watch, else until [LOADING_MILLIS] after this was made, however many calls
     * wait.
     */
    fun finishes(
        needsLog: Boolean,
        isNeeded: Boolean,
    ): Boolean {
        var interrupted = false
        var waitsWithoutLook = 0
        val hasLoaded = synchronized(monitor) {
            var looksBefore = looks
            while (!hasLoaded(needsLog) && !isBroken) {
                val left = if (isNeeded) LOOK_MILLIS else (giveUpAt - System.nanoTime()) / 1_000_000
                if (left <= 0 || isNeeded && (standsStill || looks == looksGivenUpAt)) break
                try {
                    monitor.wait(left)
                } catch (_: InterruptedException) {
                    interrupted = true
                    continue
                }
                if (!isNeeded) continue
                waitsWithoutLook = if (looks == looksBefore) waitsWithoutLook + 1 else 0
                looksBefore = looks
                if (waitsWithoutLook >= LOOKS) looksGivenUpAt = looksBefore
            }
            hasLoaded(needsLog)
        }
        if (interrupted) currentThread().interrupt()
        return hasLoaded
    }

    /** Guarded by [monitor]. */
    private fun hasLoaded(needsLog: Boolean) = if (needsLog) hasLoadedLog else hasLoadedLogger
}

/** Runs [LoadingThread.watch], which must not depend on the thread it watches. */
private class StandstillWatch(
    private val watched: LoadingThread,
) : Thread(null, null, "kern-logger-loading-watch", LOADING_STACK) {
    init {
        isDaemon = true
    }

    override fun run() = watched.watch()
}
