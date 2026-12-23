package com.fromwau.kern.logger

import platform.posix.sched_yield
import platform.posix.usleep

private const val YIELDS = 1
private const val PAUSE_MICROS = 20u

internal actual fun pauseForLock(tries: Int) {
    val _ = if (tries < YIELDS) sched_yield() else usleep(PAUSE_MICROS)
}
