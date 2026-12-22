package com.fromwau.kern.logger

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class QueueLockJvmTest {
    private val lock = QueueLock()

    /** Starts [waiting] while the lock is held, interrupts it as it waits for the lock, and gives the lock back. */
    private fun interruptWhileWaiting(waiting: Thread) {
        lock.withLock {
            waiting.start()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (waiting.state != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) Thread.onSpinWait()
            waiting.interrupt()
            // Taken off the thread as it looks for the lock again.
            while (waiting.isInterrupted && System.nanoTime() < deadline) Thread.onSpinWait()
            assertFalse(waiting.isInterrupted, "the waiting thread never saw the interrupt")
        }
        waiting.join(5_000)
    }

    @Test
    fun `a thread interrupted as it waits for the lock keeps its interrupt`() {
        val isInterrupted = AtomicBoolean()

        interruptWhileWaiting(thread(start = false) { lock.withLock { isInterrupted.set(Thread.interrupted()) } })

        assertTrue(isInterrupted.get(), "the interrupt is lost")
    }

    @Test
    fun `the lock is given back when setting the interrupt again fails`() {
        val fails = AtomicBoolean()
        val waiting = object : Thread({ lock.withLock { } }) {
            override fun interrupt() {
                if (currentThread() === this) {
                    fails.set(true)
                    throw StackOverflowError()
                }
                super.interrupt()
            }
        }
        waiting.setUncaughtExceptionHandler { _, _ -> }

        interruptWhileWaiting(waiting)

        assertTrue(fails.get(), "the interrupt was never set again")
        val taken = CountDownLatch(1)
        val _ = thread(isDaemon = true) { lock.withLock { taken.countDown() } }
        assertTrue(taken.await(5, TimeUnit.SECONDS), "the lock is never given back")
    }
}
