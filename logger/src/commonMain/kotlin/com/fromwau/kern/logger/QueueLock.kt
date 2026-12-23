package com.fromwau.kern.logger

/**
 * The lock of a queue, which every log call takes for a few steps: on native faster than a [Lock] when many threads log
 * at once, and not reentrant there. As with a [Lock], neither a full stack nor a full heap ever keeps it taken.
 */
internal expect class QueueLock() {
    inline fun <T> withLock(block: () -> T): T
}

/**
 * Whether a full heap can end a call halfway with none of its `finally` blocks run, so that what it was to take back
 * stays: HotSpot does that to a compiled method. Elsewhere a call that did not leave is still running.
 */
internal expect val mayEndHalfway: Boolean
