package com.fromwau.kern.logger

import kotlin.time.TimeMark

internal actual fun parkUntil(thread: ParkableThread, limit: TimeMark, isDone: () -> Boolean) {
    while (!isDone() && limit.hasNotPassedNow()) thread.park(-limit.elapsedNow())
}

internal actual fun threadMayWait(): Boolean = true
