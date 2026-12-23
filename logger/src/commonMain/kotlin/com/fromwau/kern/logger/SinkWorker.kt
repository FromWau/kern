@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

private val FAILURE_PAUSE: Duration = 100.milliseconds

/** What the worker of a sink calls of it. The bed says which worker calls, for [SinkWorker.sleep] and the like. */
internal interface SinkWork {
    suspend fun begin(bed: Mailbox<Unit>): Boolean

    suspend fun doRound(bed: Mailbox<Unit>): Boolean

    fun recover(): Int

    fun reportFailure(thrown: Throwable, lost: Int)

    fun end()
}

/** The worker of one sink. */
internal class SinkWorker(
    private val owner: Logger,
    private val scope: CoroutineScope,
    private val work: SinkWork,
) {
    // What the worker sleeps on, one for each worker, and the one it sleeps on now, null while it runs. A call that
    // fails as it wakes a worker may leave it asleep for good, so mend puts a new worker in a sleeping one's
    // place. Whoever takes it out of asleepOn, the worker waking or mend, goes on alone.
    @Volatile
    private var wake = Mailbox<Unit>()
    private val asleepOn = AtomicReference<Mailbox<Unit>?>(null)

    // Held by whoever puts a new worker in the place of one, with nothing else locked under it.
    private val placeLock = Lock()

    // What the worker failed with and has not recovered from, for whichever worker goes on.
    @Volatile
    private var failure: Throwable? = null

    // Made ahead, as a full heap has no room for one just when it is needed.
    private val replaced = Replaced()
    private val stoppedHalfway = StoppedHalfway()

    /** Whether the worker sleeps, or is yet to run. */
    val isAsleep: Boolean
        get() = asleepOn.load() != null

    fun isAsleepOn(bed: Mailbox<Unit>): Boolean = asleepOn.load() === bed

    fun start() {
        asleepOn.store(wake)
        launchWorker(wake)
    }

    /**
     * Puts a new worker in the place of one asleep, which a call that failed as it woke it may have left asleep for
     * good. One that is running needs none: it looks at the queue before it sleeps, or is woken here. The new one goes
     * on with the wait for a retry or for more entries where the old one was, unless its sink asks for more. Where this
     * throws, it stays due for the next log call.
     */
    // Inline, since a full stack would fail a call to it before it could say so.
    @Suppress("NOTHING_TO_INLINE")
    inline fun mend() {
        try {
            replaceWorker()
        } catch (e: Throwable) {
            owner.isMendDue = true
            throw e
        }
    }

    private fun replaceWorker() {
        owner.failAt?.invoke(Logger.Step.MENDING)
        val next = Mailbox<Unit>()
        // Both fields in one step, or two calls at once could leave wake with a worker that asleepOn no longer has.
        val old = placeLock.withLock {
            asleepOn.load()?.takeIf { asleepOn.compareAndSet(it, next) }?.also {
                owner.failAt?.invoke(Logger.Step.REPLACING)
                wake = next
            }
        } ?: return signal()
        try {
            launchWorker(next)
        } catch (e: Throwable) {
            // The old worker's wait for more entries would otherwise keep a program on Node running until it is over.
            try {
                requireStackRoom()
                old.put(Unit)
            } catch (_: Throwable) {
                // It then ends by itself, once its wait is over.
            }
            throw e
        }
        // Ends the old worker, if it can still wake.
        old.put(Unit)
    }

    fun signal() {
        try {
            owner.failAt?.invoke(Logger.Step.WAKING)
            requireStackRoom()
            wake.put(Unit)
            owner.failAt?.invoke(Logger.Step.WOKEN)
        } catch (e: Throwable) {
            owner.isMendDue = true
            throw e
        }
    }

    /** Starts a worker that counts as asleep on [bed] until it runs, so one whose start fails is replaced as well. */
    private fun launchWorker(bed: Mailbox<Unit>) {
        val worker = WorkerDispatcher(owner.workerDispatcher(), bed) { replaceStopped(bed) }
        val _ = scope.launchWithRoom(worker) {
            try {
                wokenFrom(bed)
                if (work.begin(bed)) workUntilDone(bed)
                worker.hasEnded = true
            } finally {
                if (worker.hasEnded || !isActive) {
                    worker.hasEnded = true
                    work.end()
                } else {
                    // A failure got out of the loop, or another worker took the place of this one already.
                    replaceStopped(bed)
                }
            }
        }
    }

    /** Every round of the worker that sleeps on [bed], those after a failure included. */
    private suspend inline fun workUntilDone(bed: Mailbox<Unit>) {
        while (true) {
            try {
                // In here too, as recovering can fail the same way.
                failure?.let { goOnAfter(it, bed) }
                if (work.doRound(bed)) return
            } catch (e: Throwable) {
                owner.failAt?.invoke(Logger.Step.FAILING)
                currentCoroutineContext().ensureActive()
                requirePlace(bed)
                failure = e
            }
        }
    }

    /** Has another worker take the place of the one that sleeps on [bed] when nothing resumes that one any more. */
    private fun replaceStopped(bed: Mailbox<Unit>) {
        // In this order: whoever took this worker's place set wake before its own worker left asleepOn null.
        val isAsleep = asleepOn.load() != null
        if (wake !== bed) return
        if (isAsleep) {
            // Not here, as what stopped it may be a start of a worker, which would fail again.
            owner.isMendDue = true
            return
        }
        if (failure == null) failure = stoppedHalfway
        asleepOn.store(bed)
        try {
            mend()
        } catch (_: Throwable) {
            // Left due for the next call.
        }
    }

    /** Runs [untilWoken], which waits for [bed] to be signalled, unless [mend] replaces this worker meanwhile. */
    suspend inline fun sleep(bed: Mailbox<Unit>, untilWoken: () -> Unit) {
        asleepOn.store(bed)
        untilWoken()
        wokenFrom(bed)
    }

    private fun wokenFrom(bed: Mailbox<Unit>) {
        if (!asleepOn.compareAndSet(bed, null)) throw replaced
    }

    /** Ends the worker that sleeps on [bed] if another took its place. Called after every wait that is no [sleep]. */
    fun requirePlace(bed: Mailbox<Unit>) {
        // It still counts as asleep where it failed in its sleep.
        if (asleepOn.load() != null) wokenFrom(bed)
        if (wake !== bed) throw replaced
    }

    /** Ends a worker whose place another has taken. */
    private class Replaced : CancellationException("replaced by another worker")

    private class StoppedHalfway : IllegalStateException("the worker stopped halfway, as on a full heap")

    /** Has the worker go on after [thrown], such as a heap found full between calls into the sink. */
    private suspend fun goOnAfter(thrown: Throwable, bed: Mailbox<Unit>) {
        // So the next call puts another worker in its place, and none waits for the end of the pause.
        owner.isMendDue = true
        try {
            val lost = work.recover()
            failure = null
            work.reportFailure(thrown, lost)
        } finally {
            // What fails each time, the recovery included, must not keep a processor busy.
            sleep(bed) { pauseAfterFailure { asleepOn.load() !== bed } }
        }
    }
}

/**
 * Waits out [FAILURE_PAUSE], or until [isOver]. Without a delay where a thread can wait: a full heap may have ended
 * the one thread that ends every delay, for good.
 */
internal suspend fun pauseAfterFailure(isOver: () -> Boolean) {
    if (!hasThreads) return delay(FAILURE_PAUSE)
    val end = TimeSource.Monotonic.markNow() + FAILURE_PAUSE
    parkUntil(currentParkableThread(), end, isOver)
}
