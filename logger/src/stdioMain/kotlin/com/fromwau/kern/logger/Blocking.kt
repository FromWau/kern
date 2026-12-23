package com.fromwau.kern.logger

import kotlin.time.Duration
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withTimeoutOrNull

internal actual fun sinkDispatcher(): CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)

// The threads of the dispatcher keep no process running.
internal actual suspend fun withinBackoff(limit: Duration, wait: suspend () -> Unit) {
    val _ = withTimeoutOrNull(limit) { wait() }
}
