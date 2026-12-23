@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi

internal actual class QueueLock {
    val held = AtomicInt(0)

    actual inline fun <T> withLock(block: () -> T): T {
        if (!held.compareAndSet(expectedValue = 0, newValue = 1)) waitForIt()
        try {
            return block()
        } finally {
            held.store(0)
        }
    }

    // Not a Lock, which has each thread that finds it taken sleep until it is woken: with a queue held for well under a
    // microsecond, 16 threads that logged at once spent four fifths of each call on that. Here nobody is woken, so each
    // looks again by itself.
    fun waitForIt() {
        var tries = 0
        do pauseForLock(tries++) while (!held.compareAndSet(expectedValue = 0, newValue = 1))
    }
}

/**
 * Lets other threads run before the next look at a lock that was found taken [tries] times before this one. Sleeps after
 * some of them, as whoever holds the lock may have no processor to run on.
 */
internal expect fun pauseForLock(tries: Int)

internal actual val mayEndHalfway: Boolean get() = false
