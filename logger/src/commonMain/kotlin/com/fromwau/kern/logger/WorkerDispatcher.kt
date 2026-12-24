@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable

/** A dispatcher of a coroutine that the coroutine library may stop for good, which [TaskFailures] tells it. */
internal abstract class StoppableDispatcher : CoroutineDispatcher() {
    /** Called once nothing resumes the coroutine of [context] any more. */
    abstract fun stopped(context: CoroutineContext)
}

/**
 * [behind] for the one coroutine of the worker that sleeps on [bed]. Runs [onStopped] where nothing resumes that
 * coroutine any more and none of its catch or finally blocks run: on a full heap the coroutine library can fail to
 * resume it, or to hand on what it threw. Without such a failure it counts as running, however long it waits.
 */
internal class WorkerDispatcher(
    private val behind: CoroutineDispatcher,
    val bed: Mailbox<Unit>,
    private val onStopped: () -> Unit,
) : StoppableDispatcher() {
    /** Set by the worker as it ends, after which [onStopped] runs no more. */
    val hasEnded = AtomicBoolean(false)

    // Kept only where no thread can wait: the next piece of the worker itself, and not of the app's code in a send.
    private var next: Piece? = null

    private inner class Piece(private val context: CoroutineContext, private val block: Runnable) : Runnable {
        private var hasRun = false

        override fun run() {
            if (hasRun) return
            hasRun = true
            if (next === this) next = null
            var writer: InstalledSink? = null
            var wasReporting = false
            try {
                writer = currentWriter
                wasReporting = isReporting
                block.run()
            } catch (e: Throwable) {
                stopped(context)
                currentWriter = writer
                isReporting = wasReporting
                throw e
            }
            // On the JVM a full heap can end a call into the sink or into onReport without its finally. What the app
            // logs later on this thread, which it shares with the worker, would then never reach the sink, and what
            // the logger reports from it never onReport.
            if (currentWriter !== writer) currentWriter = writer
            if (isReporting != wasReporting) isReporting = wasReporting
        }
    }

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        try {
            val piece = Piece(context, block)
            if (!hasThreads && isOwnPiece(context)) next = piece
            behind.dispatch(context, piece)
        } catch (e: Throwable) {
            dispatchFailed(context)
            throw e
        }
    }

    /**
     * Runs the worker's next piece here and now rather than when its turn comes; false where it has none, as it waits
     * for something else. For the one thread there is where none can wait.
     */
    fun runNext(): Boolean {
        val piece = next ?: return false
        piece.run()
        return true
    }

    /** Called where a piece of the coroutine of [context] could not be dispatched. */
    fun dispatchFailed(context: CoroutineContext) {
        val send = context[ContinuationInterceptor] as? SendDispatcher
        // A send that cannot be started throws into the worker, which goes on.
        if (send == null || send.hasBegun) stopped(context)
    }

    override fun stopped(context: CoroutineContext) {
        if (!hasEnded.load() && isWorker(context)) onStopped()
    }

    private fun isWorker(context: CoroutineContext): Boolean {
        val interceptor = context[ContinuationInterceptor]
        return interceptor === this || interceptor is SendDispatcher && interceptor.isWorker(context)
    }

    /** Whether the next piece of [context] runs no code of the app's that a send already began. */
    private fun isOwnPiece(context: CoroutineContext): Boolean =
        (context[ContinuationInterceptor] as? SendDispatcher)?.hasBegun != true
}

/** The dispatcher of one send into the sink, which runs on [worker]. */
internal abstract class SendDispatcher(protected val worker: WorkerDispatcher) : StoppableDispatcher() {
    /** The worker's own scope around the sink's send, once it runs. */
    val sending = AtomicReference<Job?>(null)

    /** The scope in [sending] that ends the send after the sink's timeout, once it runs. */
    val timing = AtomicReference<Job?>(null)

    val hasBegun: Boolean
        get() = sending.load() != null

    override fun stopped(context: CoroutineContext) = worker.stopped(context)

    /** Whether [context] is the worker's own, and not of a coroutine the sink started, which it may go on without. */
    fun isWorker(context: CoroutineContext): Boolean {
        // The sink has started none yet.
        if (!hasBegun) return true
        val job = context[Job] ?: return false
        return job === sending.load() || job === timing.load()
    }
}
