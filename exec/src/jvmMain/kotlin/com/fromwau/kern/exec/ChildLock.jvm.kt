package com.fromwau.kern.exec

import java.util.concurrent.locks.ReentrantLock

internal actual fun ChildLock(): ChildLock = JvmChildLock()

/** A [ChildLock] over a [ReentrantLock] and its one condition. */
private class JvmChildLock : ChildLock {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()

    override fun lock() = lock.lock()

    override fun unlock() = lock.unlock()

    override fun await() = changed.awaitUninterruptibly()

    override fun signalAll() = changed.signalAll()
}
