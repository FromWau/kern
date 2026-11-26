package com.fromwau.kern.exec

import kotlin.native.concurrent.Future
import kotlin.native.concurrent.FutureState
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.native.concurrent.waitForMultipleFutures
import kotlin.time.Duration
import kotlin.time.TimeSource

@OptIn(ObsoleteWorkersApi::class)
actual fun <T : Any> inBackground(block: () -> T): (timeout: Duration) -> T? {
    val worker = Worker.start()
    val future = worker.execute(TransferMode.SAFE, { block }) { it() }
    return { timeout ->
        if (!future.computedWithin(timeout)) {
            null
        } else {
            val result = future.result
            val _ = worker.requestTermination(processScheduledJobs = false)
            result
        }
    }
}

/** Whether this future is done within [timeout]: computed, or thrown, which reading its result rethrows. */
@OptIn(ObsoleteWorkersApi::class)
fun <T> Future<T>.computedWithin(timeout: Duration): Boolean {
    val deadline = TimeSource.Monotonic.markNow() + timeout
    // waitForMultipleFutures returns empty when any other future in the process completes first.
    while (state == FutureState.SCHEDULED && deadline.hasNotPassedNow()) {
        val left = (-deadline.elapsedNow()).inWholeMilliseconds.coerceIn(0, Int.MAX_VALUE - 1L).toInt()
        val _ = waitForMultipleFutures(listOf(this), left + 1)
    }
    return state != FutureState.SCHEDULED
}
