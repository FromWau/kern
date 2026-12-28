package com.fromwau.kern.logger

import kotlin.time.Duration
import kotlinx.coroutines.withTimeoutOrNull

// The threads of the dispatcher keep no process running.
internal actual suspend fun withinLimit(limit: Duration, wait: suspend () -> Unit) {
    val _ = withTimeoutOrNull(limit) { wait() }
}
