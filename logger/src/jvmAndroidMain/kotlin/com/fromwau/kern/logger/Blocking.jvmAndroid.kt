package com.fromwau.kern.logger

import kotlin.time.TimeMark

internal actual fun parkUntil(thread: ParkableThread, limit: TimeMark, isDone: () -> Boolean) {
    var interrupted = false
    while (!isDone() && limit.hasNotPassedNow()) {
        thread.park(-limit.elapsedNow())
        // An interrupted thread does not park, so the interrupt is put off until the wait is over.
        if (Thread.interrupted()) interrupted = true
    }
    if (interrupted) Thread.currentThread().interrupt()
}

internal actual fun keepInterrupt(thrown: Throwable) {
    if (thrown is InterruptedException) Thread.currentThread().interrupt()
}

internal actual fun threadMayWait(): Boolean = !Thread.currentThread().isInterrupted
