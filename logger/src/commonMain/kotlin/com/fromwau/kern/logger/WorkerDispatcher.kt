package com.fromwau.kern.logger

import kotlin.concurrent.Volatile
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
    @Volatile
    var hasEnded = false

    private inner class Piece(private val context: CoroutineContext, private val block: Runnable) : Runnable {
        override fun run() {
            var writer: InstalledSink? = null
            try {
                writer = currentWriter
                block.run()
            } catch (e: Throwable) {
                stopped(context)
                currentWriter = writer
                throw e
            }
            // On the JVM a full heap can end a call into the sink without its finally. What the app logs later on this
            // thread, which it shares with the worker, would then never reach the sink.
            if (currentWriter !== writer) currentWriter = writer
        }
    }

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        try {
            behind.dispatch(context, Piece(context, block))
        } catch (e: Throwable) {
            dispatchFailed(context)
            throw e
        }
    }

    /** Called where a piece of the coroutine of [context] could not be dispatched. */
    fun dispatchFailed(context: CoroutineContext) {
        val send = context[ContinuationInterceptor] as? SendDispatcher
        // A send that cannot be started throws into the worker, which goes on.
        if (send == null || send.hasBegun) stopped(context)
    }

    override fun stopped(context: CoroutineContext) {
        if (!hasEnded && isWorker(context)) onStopped()
    }

    private fun isWorker(context: CoroutineContext): Boolean {
        val interceptor = context[ContinuationInterceptor]
        return interceptor === this || interceptor is SendDispatcher && interceptor.isWorker(context)
    }
}

/** The dispatcher of one send into the sink, which runs on [worker]. */
internal abstract class SendDispatcher(protected val worker: WorkerDispatcher) : StoppableDispatcher() {
    /** The worker's own scope around the sink's send, once it runs. */
    @Volatile
    var sending: Job? = null

    /** The scope in [sending] that ends the send after the sink's timeout, once it runs. */
    @Volatile
    var timing: Job? = null

    val hasBegun: Boolean
        get() = sending != null

    override fun stopped(context: CoroutineContext) = worker.stopped(context)

    /** Whether [context] is the worker's own, and not of a coroutine the sink started, which it may go on without. */
    fun isWorker(context: CoroutineContext): Boolean {
        // The sink has started none yet.
        if (!hasBegun) return true
        val job = context[Job] ?: return false
        return job === sending || job === timing
    }
}
