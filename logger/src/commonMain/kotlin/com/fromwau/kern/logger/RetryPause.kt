package com.fromwau.kern.logger

import kotlin.time.Duration

internal val SinkFailure.backoff: Duration
    get() = when (this) {
        is SinkFailure.Drop -> backoff
        is SinkFailure.Retry -> backoff
    }

/**
 * The pause before the next try, with [failures] in a row before the one it follows. With a limit it is shortened by a
 * quarter of [spread], a number from 0 to 1.
 */
internal fun SinkFailure.Retry.pauseAfter(failures: Int, spread: Double): Duration {
    if (atMost == null) return backoff
    val doubled = backoff * (1 shl failures.coerceIn(0, MAX_DOUBLINGS))
    return minOf(doubled, atMost) * (1 - spread / 4)
}

/** As often as one can double as an Int; a second is 34 years by then. */
private const val MAX_DOUBLINGS = 30
