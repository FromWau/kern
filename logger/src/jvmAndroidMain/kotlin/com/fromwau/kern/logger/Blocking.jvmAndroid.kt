package com.fromwau.kern.logger

import kotlin.time.TimeMark

internal actual fun parkUntil(thread: ParkableThread, limit: TimeMark, isDone: () -> Boolean) {
    var interrupted = false
    while (!isDone() && limit.hasNotPassedNow()) {
        thread.park(-limit.elapsedNow())
        // An interrupted thread does not park, so the interrupt is put off until the wait is over.
        if (takeInterrupt()) interrupted = true
    }
    if (interrupted) interruptAgain()
}

internal actual fun keepInterrupt(thrown: Throwable) {
    if (thrown is InterruptedException) interruptAgain()
}

internal actual fun takeInterrupt(): Boolean = Thread.interrupted()

internal actual fun interruptAgain(): Unit = Thread.currentThread().interrupt()
