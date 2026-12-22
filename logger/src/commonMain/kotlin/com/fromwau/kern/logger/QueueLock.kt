package com.fromwau.kern.logger

/**
 * The lock of a queue, which every log call takes for a few steps: faster than a [Lock] when many threads log at once.
 * Not reentrant. As with a [Lock], a stack too full for one more call never keeps it taken.
 */
internal expect class QueueLock() {
    inline fun <T> withLock(block: () -> T): T
}
