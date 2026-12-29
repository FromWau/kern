package com.fromwau.kern.logger

/**
 * The lock of a queue, which every log call takes for a few steps: on native faster than a [Lock] when many threads log
 * at once, and not reentrant there. As with a [Lock], neither a full stack nor a full heap ever keeps it taken.
 */
internal expect class QueueLock() {
    inline fun <T> withLock(block: () -> T): T
}
