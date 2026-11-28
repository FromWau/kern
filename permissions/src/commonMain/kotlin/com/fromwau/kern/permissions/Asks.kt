package com.fromwau.kern.permissions

import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.yield
import kotlinx.coroutines.sync.withLock as withTurn
import kotlin.coroutines.CoroutineContext

/**
 * The one ask (a dialog or a prompt) shown at a time, in the order the requests came, each run in [context]; requests
 * for a [K] whose ask is open or waiting share its answer.
 */
internal class Asks<K, R>(context: CoroutineContext = Dispatchers.Default) {
    private val scope = CoroutineScope(SupervisorJob() + context)
    private val lock = reentrantLock()
    // Fair, so asks are shown in the order they came.
    private val turn = Mutex()
    private val pending = mutableMapOf<K, Ask<R>>()

    /**
     * Answers what [work] answers for [key], run once its turn comes, or shares the answer of the ask for [key] that is
     * open or waiting. [work] runs to its end once started, even when every request sharing it was cancelled, and the
     * next ask waits for it; a throw from it is thrown from each sharer's call. A [CancellationException] it throws
     * reads as a cancellation to each sharer, so [work] answers its own cancellations instead.
     */
    suspend fun ask(key: K, work: suspend () -> R): R {
        var first = false
        val ask = lock.withLock {
            pending[key]?.also { it.sharers++ } ?: Ask<R>().also {
                pending[key] = it
                first = true
            }
        }
        if (first) ask.start(key, work)
        try {
            return ask.answer.await()
        } catch (cancelled: CancellationException) {
            leave(key, ask)
            throw cancelled
        }
    }

    private fun Ask<R>.start(key: K, work: suspend () -> R) {
        // Undispatched, so the turn is queued for before this call returns, keeping the order the requests came in.
        val started = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            turn.withTurn {
                // Leaves the caller's thread, so all of the work runs in the scope's context.
                yield()
                val abandoned = lock.withLock { (sharers == 0).also { if (!it) open = true } }
                if (abandoned) return@withTurn
                val outcome = runCatching { work() }
                lock.withLock { if (pending[key] === this@start) pending.remove(key) }
                val _ = outcome.fold(answer::complete, answer::completeExceptionally)
            }
        }
        lock.withLock { job = started }
    }

    private fun leave(key: K, ask: Ask<R>) {
        val abandoned = lock.withLock {
            ask.sharers--
            if (ask.sharers > 0 || ask.open) return
            pending.remove(key)
            ask.job
        }
        abandoned?.cancel()
    }

    private class Ask<R> {
        val answer = CompletableDeferred<R>()
        var sharers = 1
        var open = false
        var job: Job? = null
    }
}
