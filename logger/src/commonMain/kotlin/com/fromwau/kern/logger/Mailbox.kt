@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.resume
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

    /** Waits for a letter, and leaves it here if the wait fails or is cancelled. */
    suspend fun take(): T {
        while (true) {
            newest.exchange(null)?.let { return it }
            try {
                suspendCancellableCoroutine { continuation ->
                    waiting.store(continuation)
                    // One put since the look above may have found nobody waiting.
                    if (newest.load() != null) waiting.exchange(null)?.resume(Unit)
                }
            } finally {
                waiting.store(null)
            }
        }
    }
}
