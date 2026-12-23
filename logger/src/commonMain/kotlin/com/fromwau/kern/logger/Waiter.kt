package com.fromwau.kern.logger

import kotlin.concurrent.Volatile
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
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

/** How long after a run was to look at the waits it counts as ended, which a busy machine seldom makes it. */
private inline val OVERDUE: Duration get() = 1.seconds

/**
 * Ends the waits of every coroutine in a flush or close of one logger at their limits, on one thread that runs only
 * while there are any. Not a timeout of the coroutine library, whose one thread for them a full heap may have ended for
 * good, and with it the wait.
 *
 * @param dispatcher makes what runs that thread, which keeps no program running.
 */
internal class Waiter(private val dispatcher: () -> CoroutineDispatcher = ::sinkDispatcher) {
    private class Wait(
        val limit: TimeMark,
        val runsInPlace: Boolean,
    ) {
        val over = Job()
    }

    // Held for a few steps at a time, with nothing of the app's run under it.
    private val lock = Lock()
    private val waits = mutableSetOf<Wait>()

    // The run that serves the waits, null for none.
    private var run: Run? = null

    /** Guarded by [lock], but for the thread's own look at [isWoken]. */
    private class Run {
        var thread: ParkableThread? = null

        /** When it looks at the waits next: at once as it starts or is woken, and at the limit it parks until. */
        var looksAt: TimeMark = TimeSource.Monotonic.markNow()

        @Volatile
        var isWoken: Boolean = false

        /** Whether it is so late that its thread must have ended, as one can on a full heap without a word. */
        val isOverdue: Boolean
            get() = looksAt.elapsedNow() > OVERDUE

        fun wake() {
            if (!isWoken) looksAt = TimeSource.Monotonic.markNow()
            isWoken = true
            thread?.unpark()
        }
    }

    /** How many wait, for a test. */
    internal val waiting: Int
        get() = lock.withLock { waits.size }

    /** Whether a thread is asked for or runs, for a test. */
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
                        val _ = wait.over.complete()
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

    private fun add(wait: Wait) {
        val started = lock.withLock {
            val _ = waits.add(wait)
            val current = run
            if (current != null) {
                if (wait.limit.isBefore(current.looksAt)) current.wake()
                // One that is only late ends itself once it finds another in its place.
                if (!current.isOverdue) return
            }
            Run().also { run = it }
        }
        try {
            // Not a coroutine, which a full heap can stop before its own code runs.
            dispatcher().dispatch(EmptyCoroutineContext, Runnable { serve(started) })
        } catch (_: Throwable) {
            giveUp(started)
        }
    }

    private fun remove(wait: Wait) {
        lock.withLock {
            if (waits.remove(wait) && waits.isEmpty()) run?.wake()
        }
    }

    private fun serve(run: Run) {
        while (true) {
            try {
                if (!serveOnce(run)) return
            } catch (_: Throwable) {
                // Out of memory, say. The waits are all still there, and none may be left without a thread.
                pause()
            }
        }
    }

    /** Ends what is due and parks until the next limit; false once nobody waits. */
    private fun serveOnce(run: Run): Boolean {
        val thread = currentParkableThread()
        // One whose start was given up, or that another replaced, may still get here.
        val due = lock.withLock { if (this.run === run) waits.filter { it.limit.hasPassedNow() } else return false }
        due.forEach { end(it) }
        val until = lock.withLock {
            // Only now, so one that a failure kept from ending is found again.
            due.forEach { val _ = waits.remove(it) }
            if (this.run !== run) return false
            val next = waits.minByOrNull { -it.limit.elapsedNow() }?.limit
            if (next == null) {
                this.run = null
                return false
            }
            run.thread = thread
            run.isWoken = false
            run.looksAt = next
            next
        }
        parkUntil(thread, until) { run.isWoken }
        return true
    }

    private fun pause() {
        try {
            currentParkableThread().park(FAILED_PAUSE)
        } catch (_: Throwable) {
            // Then without one.
        }
    }

    /** Ends every wait there is, as [failed] never ran: each caller then reports what is still queued. */
    private fun giveUp(failed: Run) {
        lock.withLock { if (run === failed) run = null }
        while (true) {
            // Those of a run that did start since are its own.
            val next = lock.withLock {
                if (run == null) waits.firstOrNull()?.also { val _ = waits.remove(it) } else null
            } ?: return
            end(next)
        }
    }

    /** Resumes the caller of [wait]: on a thread of its own where its code would run in place, which may block. */
    private fun end(wait: Wait) {
        if (wait.runsInPlace) {
            try {
                return dispatcher().dispatch(EmptyCoroutineContext, Runnable { val _ = wait.over.complete() })
            } catch (_: Throwable) {
                // Better here than never.
            }
        }
        try {
            val _ = wait.over.complete()
        } catch (_: Throwable) {
            // Its caller's dispatcher refused it, which no other may wait for.
        }
    }
}
