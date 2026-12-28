package com.fromwau.kern.logger

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable

internal actual fun sinkDispatcher(): CoroutineDispatcher = SinkDispatcher()

/** How long a thread waits for its next work before it ends. */
private const val IDLE_NANOS = 10_000_000_000L

/**
 * Runs its tasks one at a time, in order, on a [SinkThread] that is free. Not a view of `Dispatchers.IO`: a log call
 * wakes a sink on whatever stack and heap its app has left, and where those end in the middle of a dispatch, the queue
 * of that pool stays broken for the whole app, with one of its threads spinning for ever. Here a dispatch is a few
 * swaps, and one that ends between two of them costs this dispatcher alone.
 */
private class SinkDispatcher : CoroutineDispatcher() {
    private class Task(val block: Runnable) {
        /** The next to run, or the one that came before while they still wait. */
        var next: Task? = null
    }

    // The newest first.
    private val waiting = AtomicReference<Task?>(null)
    private val hasThread = AtomicBoolean(false)

    // Of the thread that runs them, but read by the next where that one died: the task it runs and those after it.
    @Volatile
    private var running: Task? = null

    @Volatile
    private var left: Task? = null

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        val task = Task(block)
        do {
            val before = waiting.get()
            task.next = before
        } while (!waiting.compareAndSet(before, task))
        if (hasThread.compareAndSet(false, true)) runOnFreeThread()
    }

    private fun runOnFreeThread() {
        try {
            SinkThread.run(this)
        } catch (e: Throwable) {
            // For the next task to try again.
            hasThread.set(false)
            throw e
        }
    }

    /** Runs all that wait, on the calling thread. */
    fun runTasks() {
        while (true) {
            if (left == null) left = oldestFirst(waiting.getAndSet(null))
            runLeft()
            hasThread.set(false)
            // One that came in between saw a thread and left it to that.
            if (waiting.get() == null || !hasThread.compareAndSet(false, true)) return
        }
    }

    private fun runLeft() {
        while (true) {
            val task = left ?: return
            left = task.next
            running = task
            try {
                task.block.run()
            } catch (_: Throwable) {
                // The coroutine library's own failure, as on a full heap, which must not take the rest with it.
            }
            running = null
        }
    }

    /** Goes on without the task whose thread died in it. */
    fun threadDied() {
        (running?.block as? WatchedTask)?.died()
        running = null
        runOnFreeThread()
    }

    private fun oldestFirst(tasks: Task?): Task? {
        var first: Task? = null
        var rest = tasks
        while (rest != null) {
            val following = rest.next
            rest.next = first
            first = rest
            rest = following
        }
        return first
    }
}

/** A thread that runs one [SinkDispatcher] after the other, and ends once it had none for a while. */
private class SinkThread(first: SinkDispatcher) : Thread("kern-logger") {
    /** One rest of [thread], to be ended by whoever takes it. */
    private class Rest(val thread: SinkThread) {
        val isTaken = AtomicBoolean(false)

        /** The one that began before it. */
        var next: Rest? = null
    }

    private val work = AtomicReference<SinkDispatcher?>(first)

    init {
        isDaemon = true
        // Not that of the app's thread that happened to need this one, which it would keep in memory.
        contextClassLoader = SinkThread::class.java.classLoader
        // On a full heap HotSpot can end a compiled method without its catch blocks, and the thread with it. Left to
        // the app's handler, that ends an app on Android.
        setUncaughtExceptionHandler { _, _ -> work.get()?.threadDied() }
    }

    override fun run() {
        while (true) {
            work.get()?.runTasks()
            work.set(null)
            // What a sink left behind.
            val _ = interrupted()
            if (!waitForWork()) return
        }
    }

    private fun waitForWork(): Boolean {
        val rest = Rest(this)
        do {
            val before = resting.get()
            rest.next = before
        } while (!resting.compareAndSet(before, rest))
        var end = System.nanoTime() + IDLE_NANOS
        var isLate = false
        while (work.get() == null) {
            val left = end - System.nanoTime()
            if (left > 0) {
                LockSupport.parkNanos(left)
                val _ = interrupted()
            } else {
                if (isLate || rest.isTaken.compareAndSet(false, true)) return false
                // Whoever took it brings work in a moment, unless it ran out of room for that.
                isLate = true
                end += IDLE_NANOS
            }
        }
        return true
    }

    companion object {
        // Those that wait for work, the last to begin first, and some whose wait is over.
        private val resting = AtomicReference<Rest?>(null)

        /** Has a free thread, or a new one, run what waits in [dispatcher]. */
        fun run(dispatcher: SinkDispatcher) {
            while (true) {
                val rest = resting.get() ?: break
                if (!resting.compareAndSet(rest, rest.next)) continue
                if (!rest.isTaken.compareAndSet(false, true)) continue
                rest.thread.work.set(dispatcher)
                LockSupport.unpark(rest.thread)
                return
            }
            SinkThread(dispatcher).start()
        }
    }
}
