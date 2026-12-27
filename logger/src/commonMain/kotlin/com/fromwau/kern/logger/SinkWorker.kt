@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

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

// Worked out at each use, as an initializer would first run after a failure, and a full heap can break it for good.
private inline val FAILURE_PAUSE: Duration get() = 100.milliseconds

/**
 * What a [SinkWorker] needs of its sink. It runs in the worker, which waits only in [SinkWorker.sleep] on the given
 * bed, or calls [SinkWorker.requirePlace] after any other wait, but for two things. [startFailed] runs on the thread
 * that tried to start a worker, often one of the app's. And where no thread can wait, a flush or close writes on its
 * caller's stack, and calls [recover] and [reportFailure] there.
 */
internal interface SinkWork {
    /** Waits until the sink may be called; false when it never may, and the worker is to end. */
    suspend fun begin(bed: Mailbox<Unit>): Boolean

    /** Does what is due, or sleeps where nothing is; true once the worker is done for good. */
    suspend fun doRound(bed: Mailbox<Unit>): Boolean

    /** Ends what a round that broke with [thrown] left undone, its entries included. Returns how many that lost. */
    fun recover(thrown: Throwable): Int

    /** Says that the worker that sleeps on [bed] could not start because of [thrown], until [started]. */
    fun startFailed(thrown: Throwable, bed: Mailbox<Unit>)

    /** Says that a worker runs now. */
    fun started()

    /** Says that the worker goes on after [thrown], which lost [lost] entries. */
    fun reportFailure(thrown: Throwable, lost: Int)

    /** Runs once the worker has ended for good, and no other follows. */
    fun end()
}

/**
 * The coroutine that makes the calls into one sink, and whichever takes its place: a full heap or stack can stop it
 * anywhere, or fail the call that was to wake it.
 *
 * Each worker sleeps on a [Mailbox] of its own, its bed, by which it is known here. It is
 * - **asleep** while [asleepOn] and [wake] both hold its bed, from before it first runs;
 * - **running** while [wake] holds its bed and [asleepOn] is null. Only this one acts for the sink;
 * - **replaced** once [wake] holds another bed. It ends as it next wakes or calls [requirePlace], with no effect.
 *
 * One asleep may be replaced at any time, by [mend], as it is in the middle of nothing: whoever takes its bed out of
 * [asleepOn], itself or its successor, goes on alone. One that runs is replaced only on evidence that nothing resumes
 * it any more, which its [WorkerDispatcher] finds in its own jobs and not in those the sink started. Where that is
 * unclear it counts as running: the sink then stays silent, where two workers would call it at once.
 */
internal class SinkWorker(
    private val owner: Logger,
    private val scope: CoroutineScope,
    private val work: SinkWork,
) {
    private val wake = AtomicReference(Mailbox<Unit>())
    private val asleepOn = AtomicReference<Mailbox<Unit>?>(null)

    // Guards the change of both to a successor's bed. Nothing else is locked under it.
    private val placeLock = Lock()

    // What the worker failed with and has not recovered from, for whichever worker goes on.
    private val failure = AtomicReference<Throwable?>(null)

    // Made ahead, as a full heap has no room for one just when it is needed.
    private val replaced = Replaced()
    private val stoppedHalfway = StoppedHalfway()

    // Of the worker started last.
    private val dispatcher = AtomicReference<WorkerDispatcher?>(null)

    val isAsleep: Boolean
        get() = asleepOn.load() != null

    /** Whether no other worker took the place of the one that sleeps on [bed]. */
    fun hasPlace(bed: Mailbox<Unit>): Boolean = wake.load() === bed

    fun isAsleepOn(bed: Mailbox<Unit>): Boolean = asleepOn.load() === bed

    fun start() {
        val bed = wake.load()
        asleepOn.store(bed)
        launchWorker(bed)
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
        // Before the old worker loses its place, or it would end with none to write what is queued.
        requireStackRoom(DEPTH_BEFORE_LAUNCH)
        val next = Mailbox<Unit>()
        // Both fields in one step, or two calls at once could leave wake with a worker that asleepOn no longer has.
        val old = placeLock.withLock {
            asleepOn.load()?.takeIf { asleepOn.compareAndSet(it, next) }?.also {
                owner.failAt?.invoke(Logger.Step.REPLACING)
                wake.store(next)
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

    /** Wakes the worker. Where this throws, a new one is due in its place at the next log call. */
    fun signal() {
        try {
            owner.failAt?.invoke(Logger.Step.WAKING)
            requireStackRoom()
            wake.load().put(Unit)
            owner.failAt?.invoke(Logger.Step.WOKEN)
        } catch (e: Throwable) {
            owner.isMendDue = true
            throw e
        }
    }

    /** Has the worker go on here and now where no thread can wait, as [WorkerDispatcher.runNext] says. */
    fun runNext(): Boolean = dispatcher.load()?.runNext() == true

    /** Starts a worker that counts as asleep on [bed] until it runs, so one whose start fails is replaced as well. */
    private fun launchWorker(bed: Mailbox<Unit>) {
        try {
            launchOn(bed)
        } catch (e: Throwable) {
            work.startFailed(e, bed)
            throw e
        }
    }

    private fun launchOn(bed: Mailbox<Unit>) {
        val worker = WorkerDispatcher(owner.workerDispatcher(), bed) { replaceStopped(bed) }
        dispatcher.store(worker)
        val _ = scope.launchWithRoom(worker) {
            try {
                wokenFrom(bed)
                work.started()
                if (work.begin(bed)) workUntilDone(bed)
                worker.hasEnded.store(true)
            } finally {
                if (worker.hasEnded.load() || !isActive) {
                    worker.hasEnded.store(true)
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
                failure.load()?.let { goOnAfter(it, bed) }
                if (work.doRound(bed)) return
            } catch (e: Throwable) {
                owner.failAt?.invoke(Logger.Step.FAILING)
                currentCoroutineContext().ensureActive()
                requirePlace(bed)
                failure.store(e)
            }
        }
    }

    /** Has another worker take the place of the one that sleeps on [bed] when nothing resumes that one any more. */
    private fun replaceStopped(bed: Mailbox<Unit>) {
        // In this order: whoever took this worker's place set wake before its own worker left asleepOn null.
        val isAsleep = asleepOn.load() != null
        if (wake.load() !== bed) return
        if (isAsleep) {
            // Not here, as what stopped it may be a start of a worker, which would fail again.
            owner.isMendDue = true
            return
        }
        val _ = failure.compareAndSet(null, stoppedHalfway)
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
        if (wake.load() !== bed) throw replaced
    }

    /** Ends a worker whose place another has taken. */
    private class Replaced : CancellationException("replaced by another worker")

    private class StoppedHalfway : IllegalStateException("the worker stopped halfway, as on a full heap")

    /** Has the worker go on after [thrown], such as a heap found full between calls into the sink. */
    private suspend fun goOnAfter(thrown: Throwable, bed: Mailbox<Unit>) {
        // So the next call puts another worker in its place, and none waits for the end of the pause.
        owner.isMendDue = true
        try {
            val lost = work.recover(thrown)
            failure.store(null)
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
