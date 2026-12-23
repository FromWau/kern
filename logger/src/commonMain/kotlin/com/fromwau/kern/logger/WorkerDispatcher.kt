package com.fromwau.kern.logger

import kotlin.concurrent.Volatile
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.channels.Channel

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
    val bed: Channel<Unit>,
    private val onStopped: () -> Unit,
) : StoppableDispatcher() {
    /** Set by the worker as it ends, after which [onStopped] runs no more. */
    @Volatile
    var hasEnded = false

    /** The worker's own scope around the sink's send. */
    @Volatile
    var sending: Job? = null

    /** The scope in [sending] that ends the send after the sink's timeout. */
    @Volatile
    var timing: Job? = null

    private inner class Piece(private val context: CoroutineContext, private val block: Runnable) : Runnable {
        override fun run() {
            try {
                block.run()
            } catch (e: Throwable) {
                stopped(context)
                throw e
            }
        }
    }

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        try {
            behind.dispatch(context, Piece(context, block))
        } catch (e: Throwable) {
            stopped(context)
            throw e
        }
    }

    override fun stopped(context: CoroutineContext) {
        if (!hasEnded && isWorker(context)) onStopped()
    }

    /** Whether [context] is the worker's own, and not of a coroutine the sink started, which it may go on without. */
    private fun isWorker(context: CoroutineContext): Boolean {
        if (context[ContinuationInterceptor] === this) return true
        val job = context[Job] ?: return false
        return job === sending || job === timing
    }
}
