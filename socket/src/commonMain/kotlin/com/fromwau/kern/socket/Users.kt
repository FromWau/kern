package com.fromwau.kern.socket

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.decrementAndFetch
import kotlin.concurrent.atomics.incrementAndFetch

/** Counts the calls using a descriptor, so [release] runs after a close only once the last of them is done. */
@OptIn(ExperimentalAtomicApi::class)
internal class Users(private val release: () -> Unit) {
    // The count of calls in its low bits, and CLOSED once close() was called.
    private val state = AtomicInt(0)
    private val closing: CompletableJob = Job()

    private val closed: Boolean get() = state.load() and CLOSED != 0

    /** Counts one more call, or says false where the descriptor is closed and the call must not start. */
    fun enter(): Boolean {
        while (true) {
            val now = state.load()
            if (now and CLOSED != 0) return false
            if (state.compareAndSet(now, now + 1)) return true
        }
    }

    /** Counts one more call on behalf of the running one that calls it, which may then outlast a [close]. */
    fun share() {
        val _ = state.incrementAndFetch()
    }

    fun leave() {
        if (state.decrementAndFetch() == CLOSED) release()
    }

    fun close() {
        while (true) {
            val now = state.load()
            if (now and CLOSED != 0) return
            if (state.compareAndSet(now, now or CLOSED)) {
                closing.complete()
                if (now == 0) release()
                return
            }
        }
    }

    /** What [ready] answered, or [SocketError.Closed] where [close] is called first. */
    suspend fun awaitUnlessClosed(ready: suspend () -> EmptyResult<SocketError>): EmptyResult<SocketError> {
        if (closed) return Err(SocketError.Closed)
        return coroutineScope {
            val waiting = async { ready() }
            val answer = select {
                waiting.onAwait { it }
                closing.onJoin { Err(SocketError.Closed) }
            }
            waiting.cancel()
            if (closed) Err(SocketError.Closed) else answer
        }
    }

    private companion object {
        const val CLOSED = 1 shl 30
    }
}
