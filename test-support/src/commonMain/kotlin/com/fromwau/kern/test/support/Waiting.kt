package com.fromwau.kern.test.support

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Whether [condition] holds within [timeout], asked every [every] in real time: on [Dispatchers.Default], so runTest's
 * virtual clock does not skip the wait.
 */
public suspend fun becomesTrue(
    timeout: Duration,
    every: Duration = 50.milliseconds,
    condition: () -> Boolean,
): Boolean = withContext(Dispatchers.Default) {
    val deadline = TimeSource.Monotonic.markNow() + timeout
    while (!condition()) {
        if (deadline.hasPassedNow()) return@withContext false
        delay(every)
    }
    true
}

/** Waits until [condition] holds, asked every 5 ms in real time; fails the test when it has not within [timeout]. */
public suspend fun eventually(
    timeout: Duration = 5.seconds,
    condition: () -> Boolean,
) {
    if (!becomesTrue(timeout, every = 5.milliseconds, condition)) throw AssertionError("not true within $timeout")
}

/** Waits [duration] of real time, which runTest's virtual clock would otherwise skip. */
public suspend fun realDelay(duration: Duration) {
    withContext(Dispatchers.Default) { delay(duration) }
}
