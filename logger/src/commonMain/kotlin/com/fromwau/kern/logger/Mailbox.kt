@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Hands one coroutine the newest of what is put here. No Channel, as one whose receive runs out of memory keeps the
 * coroutine's thread spinning for good.
 */
internal class Mailbox<T : Any> {
    private val newest = AtomicReference<T?>(null)
    private val waiting = AtomicReference<CancellableContinuation<Unit>?>(null)

    fun put(letter: T) {
        newest.store(letter)
        waiting.exchange(null)?.resume(Unit)
    }

    /**
     * Waits for a letter, and leaves it here if the wait fails or is cancelled. Only one waits at a time: a second
     * fails with an IllegalStateException, and one that is cancelled gives up its place and takes nobody else's.
     *
     * One that has picked its letter up already takes it along as it is cancelled, so a `withTimeoutOrNull` around this
     * that ends just then returns null and the letter is gone. That is harmless in `InstalledSink.gather`, after which
     * the worker looks at the queue anyway.
     */
    suspend fun take(): T {
        while (true) {
            newest.exchange(null)?.let { return it }
            var own: CancellableContinuation<Unit>? = null
            try {
                suspendCancellableCoroutine { continuation ->
                    own = continuation
                    if (!takePlace(continuation)) {
                        continuation.resumeWithException(IllegalStateException("another coroutine waits here already"))
                    } else if (newest.load() != null) {
                        // One put since the look above may have found nobody waiting.
                        waiting.exchange(null)?.resume(Unit)
                    }
                }
            } finally {
                own?.let { val _ = waiting.compareAndSet(it, null) }
            }
        }
    }

    private fun takePlace(continuation: CancellableContinuation<Unit>): Boolean {
        while (true) {
            val current = waiting.load()
            if (current != null && current.isActive) return false
            if (waiting.compareAndSet(current, continuation)) return true
        }
    }
}
