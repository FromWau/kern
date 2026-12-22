package com.fromwau.kern.logger

import java.util.concurrent.atomic.AtomicIntegerFieldUpdater
import java.util.concurrent.locks.LockSupport

private const val PARK_NANOS = 20_000L

internal actual class QueueLock {
    // A field of its own rather than an atomic, since only a plain write to a field takes no call.
    @Volatile
    @JvmField
    var held: Int = 0

    actual inline fun <T> withLock(block: () -> T): T {
        if (!HELD.compareAndSet(this, 0, 1)) waitForIt()
        try {
            return block()
        } finally {
            held = 0
        }
    }

    // Whoever holds it wakes nobody, as that takes a call, so each waiting thread looks again by itself. It parks
    // early: with many threads after one lock, looking more often slows all of them down.
    fun waitForIt() {
        Thread.yield()
        var interrupted = false
        while (!HELD.compareAndSet(this, 0, 1)) {
            LockSupport.parkNanos(this, PARK_NANOS)
            // An interrupted thread does not park, so the interrupt is put off.
            if (Thread.interrupted()) interrupted = true
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    companion object {
        @JvmField
        val HELD: AtomicIntegerFieldUpdater<QueueLock> =
            AtomicIntegerFieldUpdater.newUpdater(QueueLock::class.java, "held")
    }
}
