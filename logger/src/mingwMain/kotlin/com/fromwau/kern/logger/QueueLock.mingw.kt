package com.fromwau.kern.logger

import platform.windows.Sleep

/** Windows sleeps for a millisecond or more or not at all, so only a lock that stays taken is worth a sleep. */
private const val YIELDS = 1_000

// Not usleep, which rounds less than a millisecond down to Sleep(0), so a thread would never sleep.
internal actual fun pauseForLock(tries: Int) {
    Sleep(if (tries < YIELDS) 0u else 1u)
}
