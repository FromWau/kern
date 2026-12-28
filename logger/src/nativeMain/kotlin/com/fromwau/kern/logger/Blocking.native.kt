package com.fromwau.kern.logger

import kotlin.time.TimeMark
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

internal actual fun sinkDispatcher(): CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)

internal actual fun parkUntil(thread: ParkableThread, limit: TimeMark, isDone: () -> Boolean) {
    while (!isDone() && limit.hasNotPassedNow()) thread.park(-limit.elapsedNow())
}

internal actual fun keepInterrupt(thrown: Throwable): Unit = Unit

internal actual fun takeInterrupt(): Boolean = false

internal actual fun interruptAgain(): Unit = Unit
