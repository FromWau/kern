@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.joinAll

// Worked out at each use, as an initializer would first run after a failure, and a full heap can break it for good.
private inline val FAILED_PAUSE: Duration get() = 10.milliseconds

internal fun TimeMark.isBefore(other: TimeMark): Boolean = elapsedNow() > other.elapsedNow()

/**
 * Ends the waits of every coroutine in a flush or close of one sink at their limits, on one thread that runs only
 * while there are any. Not a timeout of the coroutine library, whose one thread for them a full heap may have ended for
 * good, and with it the wait.
 *
 * It may end the thread here just as well, without a word. So each wait brings a new one, which takes over every wait
 * there is and ends the one before it, unless another has done so since: none relies on a thread that has not looked at
 * it, and only one stays.
 *
 * @param dispatcher makes what runs that thread, which keeps no program running.
 */
internal class Waiter(private val dispatcher: () -> CoroutineDispatcher = ::sinkDispatcher) {
    private class Wait(
        val limit: TimeMark,
        val runsInPlace: Boolean,
    ) {
        val over = Job()

        /** Its place among all waits ever added, from one. */
        var number: Long = 0
    }

    // Held for a few steps at a time, with nothing of the app's run under it.
    private val lock = Lock()
    private val waits = mutableSetOf<Wait>()

    // No later than the first limit of the waits, null for none: so a run need not look through all of them.
    private var nearest: TimeMark? = null
    private var added = 0L

    // The number of the last wait that a run knew of as it parked.
    private var lastServed = 0L

    // The run that serves the waits, the last to begin; null for none.
    private var run: Run? = null

    /** What one thread does here. Guarded by [lock], but for the thread's own look at [isWoken]. */
    private class Run {
        var hasBegun: Boolean = false
        var thread: ParkableThread? = null

        val isWoken = AtomicBoolean(false)

        fun wake() {
            isWoken.store(true)
            thread?.unpark()
        }
    }

    /** How many wait, for a test. */
    internal val waiting: Int
        get() = lock.withLock { waits.size }

    /** Runs on the thread each time it wakes, so a test can have it never go on, as on a full heap. */
    internal val afterPark = AtomicReference<(() -> Unit)?>(null)

    /** Runs before a wait is ended, so a test can fail that. */
    internal val beforeEnd = AtomicReference<(() -> Unit)?>(null)

    /** Whether a thread serves the waits, for a test. */
    internal val isRunning: Boolean
        get() = lock.withLock { run != null }

    /**
     * Waits until every one of [jobs] has ended, or until [limit]; a cancel ends it at once, and so does a thread that
     * cannot be had. Where no thread can wait nothing can hang either, so there it waits for [jobs] alone.
     */
    suspend fun awaitEnded(jobs: List<Job>, limit: TimeMark) {
        val context = currentCoroutineContext()
        if (jobs.all { it.isCompleted }) return context.ensureActive()
        if (!hasThreads) return jobs.joinAll()
        val caller = context[ContinuationInterceptor] as? CoroutineDispatcher
        val wait = Wait(limit, runsInPlace = caller?.isDispatchNeeded(context) != true)
        try {
            val handles = jobs.map { job ->
                job.invokeOnCompletion {
                    if (jobs.all { it.isCompleted }) {
                        // This may run on a sink's worker, which code of the caller's must not hold up.
                        if (wait.runsInPlace) {
                            end(wait)
                        } else {
                            val _ = wait.over.complete()
                        }
                    }
                }
            }
            try {
                add(wait)
                wait.over.join()
            } finally {
                handles.forEach { it.dispose() }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // The caller reports what is still queued, which beats what broke here reaching the app.
        } finally {
            remove(wait)
        }
    }

    /** Adds [wait] and has a thread serve it; throws where none can be had. */
    private fun add(wait: Wait) {
        lock.withLock {
            val _ = waits.add(wait)
            wait.number = ++added
            if (nearest?.isBefore(wait.limit) != true) nearest = wait.limit
        }
        val next = Run()
        // Not a coroutine, which a full heap can stop before its own code runs.
        val serving = Runnable { serve(next, wait) }
        val one = dispatcher()
        one.dispatch(EmptyCoroutineContext, serving)
        try {
            // Runs after the first, and so goes on where a full heap ended that halfway.
            one.dispatch(EmptyCoroutineContext, serving)
        } catch (_: Throwable) {
            // Then the first is alone.
        }
    }

    private fun remove(wait: Wait) {
        lock.withLock {
            if (waits.remove(wait) && waits.isEmpty()) {
                nearest = null
                run?.wake()
            }
        }
    }

    private fun serve(run: Run, wait: Wait) {
        while (true) {
            try {
                if (!begin(run, wait) || !serveOnce(run)) return
            } catch (_: Throwable) {
                // Out of memory, say. The waits are all still there, and none may be left without a thread.
                pause()
            }
        }
    }

    /**
     * Puts [next], once, in the place of the run before it, whose thread ends if it still lives. False where [wait],
     * which brought it, needs none any more.
     */
    private fun begin(next: Run, wait: Wait): Boolean {
        val before = lock.withLock {
            if (next.hasBegun) return true
            if (wait.number <= lastServed || wait !in waits) return false
            next.hasBegun = true
            run.also { run = next }
        }
        before?.wake()
        return true
    }

    /** Ends what is due and parks until the next limit; false once nobody waits. */
    private fun serveOnce(run: Run): Boolean {
        val thread = currentParkableThread()
        val due = lock.withLock {
            // Another may have taken over.
            if (this.run !== run) return false
            if (nearest.hasPassed()) waits.filter { it.limit.hasPassedNow() } else emptyList()
        }
        due.forEach { end(it) }
        val until = lock.withLock {
            // Only what has ended: a full heap can also end the thread that was to resume a caller.
            due.forEach { if (it.over.isCompleted) waits.remove(it) }
            if (this.run !== run) return false
            if (nearest.hasPassed()) nearest = waits.minByOrNull { -it.limit.elapsedNow() }?.limit
            val next = if (nearest.hasPassed()) TimeSource.Monotonic.markNow() + FAILED_PAUSE else nearest
            if (next == null) {
                this.run = null
                return false
            }
            run.thread = thread
            run.isWoken.store(false)
            lastServed = added
            next
        }
        parkUntil(thread, until) { run.isWoken.load() }
        afterPark.load()?.invoke()
        return true
    }

    private fun TimeMark?.hasPassed(): Boolean = this != null && hasPassedNow()

    private fun pause() {
        try {
            currentParkableThread().park(FAILED_PAUSE)
        } catch (_: Throwable) {
            // Then without one.
        }
    }

    /** Resumes the caller of [wait]: on a thread of its own where its code would run in place, which may block. */
    private fun end(wait: Wait) {
        if (wait.runsInPlace) {
            try {
                return dispatcher().dispatch(EmptyCoroutineContext, Runnable { resume(wait) })
            } catch (_: Throwable) {
                // Better here than never.
            }
        }
        resume(wait)
    }

    private fun resume(wait: Wait) {
        while (!wait.over.isCompleted) {
            try {
                beforeEnd.load()?.invoke()
                val _ = wait.over.complete()
            } catch (_: Throwable) {
                // A full heap can fail this before it did a thing. Where it did, the caller's dispatcher refused it.
                if (!wait.over.isCompleted) pause()
            }
        }
    }
}
