@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable

/**
 * [behind] for the one coroutine of a sink's worker. Runs [onNothingLeft] after each piece of it with none to follow
 * yet: the worker then sleeps, or has stopped halfway. On a full heap the coroutine library fails to hand on what a
 * coroutine threw, and then resumes it no more: none of its catch or finally blocks run.
 */
internal class WorkerDispatcher(
    private val behind: CoroutineDispatcher,
    private val onNothingLeft: () -> Unit,
) : CoroutineDispatcher() {
    /** Set by the worker as it ends, after which [onNothingLeft] runs no more. */
    @Volatile
    var hasEnded = false

    // Whether the worker waits for something of others, such as the sink's own code.
    @Volatile
    private var isSuspended = false

    // The one piece of the worker that is still to run, if any.
    private val next = AtomicReference<Piece?>(null)

    private inner class Piece(private val block: Runnable) : Runnable {
        override fun run() {
            val _ = next.compareAndSet(this, null)
            try {
                block.run()
            } finally {
                if (!hasEnded && !isSuspended && next.load() == null) onNothingLeft()
            }
        }
    }

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        val piece = Piece(block)
        next.store(piece)
        try {
            behind.dispatch(context, piece)
        } catch (e: Throwable) {
            val _ = next.compareAndSet(piece, null)
            throw e
        }
    }

    /** Runs [block], which may suspend the worker for as long as it likes without its having stopped. */
    suspend inline fun suspended(block: suspend () -> Unit) {
        isSuspended = true
        try {
            block()
        } finally {
            isSuspended = false
        }
    }
}
