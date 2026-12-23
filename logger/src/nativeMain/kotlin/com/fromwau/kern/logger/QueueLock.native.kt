@file:OptIn(ExperimentalAtomicApi::class, ExperimentalForeignApi::class)

package com.fromwau.kern.logger

import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.sched_yield
import platform.posix.usleep

private const val PAUSE_MICROS = 20u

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
    // looks again by itself. It sleeps in between, as whoever holds the lock may have no processor to run on.
    fun waitForIt() {
        val _ = sched_yield()
        while (!held.compareAndSet(expectedValue = 0, newValue = 1)) {
            val _ = usleep(PAUSE_MICROS)
        }
    }
}
