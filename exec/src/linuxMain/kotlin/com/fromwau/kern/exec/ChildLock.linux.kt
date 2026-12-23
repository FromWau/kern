@file:OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)

package com.fromwau.kern.exec

import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.createCleaner
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.free
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import platform.posix.pthread_cond_broadcast
import platform.posix.pthread_cond_destroy
import platform.posix.pthread_cond_init
import platform.posix.pthread_cond_t
import platform.posix.pthread_cond_wait
import platform.posix.pthread_mutex_destroy
import platform.posix.pthread_mutex_init
import platform.posix.pthread_mutex_lock
import platform.posix.pthread_mutex_t
import platform.posix.pthread_mutex_unlock

internal actual fun ChildLock(): ChildLock = PthreadChildLock()

private data class Handles(val mutex: pthread_mutex_t, val changed: pthread_cond_t)

/** A [ChildLock] over a pthread mutex and condition, freed by a cleaner once unreachable. */
private class PthreadChildLock : ChildLock {
    private val mutex = nativeHeap.alloc<pthread_mutex_t>().also { pthread_mutex_init(it.ptr, null) }
    private val changed = nativeHeap.alloc<pthread_cond_t>().also { pthread_cond_init(it.ptr, null) }

    @Suppress("unused")
    private val cleaner = createCleaner(Handles(mutex, changed)) { (val mutex, val changed) ->
        pthread_cond_destroy(changed.ptr)
        pthread_mutex_destroy(mutex.ptr)
        nativeHeap.free(changed)
        nativeHeap.free(mutex)
    }

    override fun lock() {
        pthread_mutex_lock(mutex.ptr)
    }

    override fun unlock() {
        pthread_mutex_unlock(mutex.ptr)
    }

    // pthread_cond_wait never ends early for a signal: it resumes the wait or returns as a spurious wakeup.
    override fun await() {
        pthread_cond_wait(changed.ptr, mutex.ptr)
    }

    override fun signalAll() {
        pthread_cond_broadcast(changed.ptr)
    }
}
