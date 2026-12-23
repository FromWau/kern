package com.fromwau.kern.logger

import platform.posix.sched_yield
import platform.posix.usleep

/**
 * With 1, threads still slept once the lock was free, which made a call twice as slow with 16 of them on a full queue.
 * With 50 it was no faster and took five times the processor time.
 */
private const val YIELDS = 10
private const val PAUSE_MICROS = 20u

internal actual fun pauseForLock(tries: Int) {
    val _ = if (tries < YIELDS) sched_yield() else usleep(PAUSE_MICROS)
}
