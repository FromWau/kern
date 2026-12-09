package com.fromwau.kern.exec

import java.util.concurrent.locks.ReentrantLock

internal actual class ChildLock {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()

    actual fun lock() = lock.lock()

    actual fun unlock() = lock.unlock()

    actual fun await() = changed.awaitUninterruptibly()

    actual fun signalAll() = changed.signalAll()
}
