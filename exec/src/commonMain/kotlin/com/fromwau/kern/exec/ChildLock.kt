package com.fromwau.kern.exec

/** A mutex with one condition, guarding a child's events. */
internal expect class ChildLock() {
    fun lock()

    fun unlock()

    /** Waits for [signalAll], letting go of the lock meanwhile; an interrupt does not end the wait. */
    fun await()

    fun signalAll()
}
