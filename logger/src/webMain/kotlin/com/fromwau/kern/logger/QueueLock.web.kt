package com.fromwau.kern.logger

internal actual class QueueLock {
    val lock = Lock()

    actual inline fun <T> withLock(block: () -> T): T = lock.withLock(block)
}

internal actual val mayEndHalfway: Boolean get() = false
