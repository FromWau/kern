package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlin.time.measureTime
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class WaiterThreadedTest {
    private val starts = atomic(0)
    private val isRefusing = atomic(false)
    private val isLosing = atomic(false)

    /** Counts what is run on it. Throws instead while [isRefusing], and forgets it while [isLosing]. */
    private inner class Counting : CoroutineDispatcher() {
        private val behind = sinkDispatcher()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            starts.incrementAndGet()
            if (isRefusing.value) error("no thread")
            if (isLosing.value) return
            behind.dispatch(context, block)
        }
    }

    private val waiter = Waiter { Counting() }
    private val never = listOf(Job())

    private fun inTime(limit: Duration) = TimeSource.Monotonic.markNow() + limit

    private fun test(body: suspend CoroutineScope.() -> Unit) = runTest { withContext(Dispatchers.Default) { body() } }

    @Test
    fun `one thread ends every wait at its own limit and then itself`() = test {
        val waits = List(200) { index ->
            launch {
                val limit = (100 + index % 10 * 20).milliseconds
                val took = measureTime { waiter.awaitEnded(never, inTime(limit)) }
                assertTrue(took >= limit, "$took of $limit")
            }
        }
        eventually { waiter.waiting == 200 }
        waits.joinAll()
        eventually { !waiter.isRunning }
        assertEquals(1, starts.value)
        waiter.awaitEnded(never, inTime(1.milliseconds))
        assertEquals(2, starts.value, "started again when needed")
    }

    @Test
    fun `a shorter wait is not held up by a longer one before it`() = test {
        val long = launch { waiter.awaitEnded(never, inTime(1.minutes)) }
        eventually { waiter.waiting == 1 }
        assertTrue(measureTime { waiter.awaitEnded(never, inTime(50.milliseconds)) } < 5.seconds)
        long.cancelAndJoin()
    }

    @Test
    fun `a cancel ends a wait at once and the thread with the last of them`() = test {
        val wait = launch { waiter.awaitEnded(never, inTime(1.minutes)) }
        eventually { waiter.waiting == 1 }
        assertTrue(measureTime { wait.cancelAndJoin() } < 5.seconds)
        eventually { !waiter.isRunning && waiter.waiting == 0 }
    }

    @Test
    fun `a wait ends with the last of its jobs`() = test {
        val jobs = List(2) { Job() }
        val wait = launch { waiter.awaitEnded(jobs, inTime(1.minutes)) }
        eventually { waiter.waiting == 1 }
        assertTrue(jobs[0].complete())
        assertTrue(wait.isActive)
        assertTrue(jobs[1].complete())
        eventually { wait.isCompleted }
        eventually { !waiter.isRunning }
    }

    @Test
    fun `a thread that cannot be had ends the wait and is asked for again by the next`() = test {
        isRefusing.value = true
        assertTrue(measureTime { waiter.awaitEnded(never, inTime(1.minutes)) } < 5.seconds)
        assertFalse(waiter.isRunning)
        isRefusing.value = false

        assertTrue(measureTime { waiter.awaitEnded(never, inTime(100.milliseconds)) } >= 100.milliseconds)
    }

    @Test
    fun `a caller that blocks where it is resumed holds up no other`() = test {
        val release = Gate()
        val isBlocking = atomic(false)
        val blocking = launch(Dispatchers.Unconfined) {
            waiter.awaitEnded(never, inTime(50.milliseconds))
            isBlocking.value = true
            release.await(20.seconds)
        }
        eventually { isBlocking.value }
        assertTrue(measureTime { waiter.awaitEnded(never, inTime(50.milliseconds)) } < 5.seconds)
        release.open()
        blocking.join()
    }

    @Test
    fun `a thread that a full heap ended is replaced at the next wait and ends the ones before it`() = test {
        isLosing.value = true
        val stranded = launch { waiter.awaitEnded(never, inTime(50.milliseconds)) }
        eventually { waiter.waiting == 1 && starts.value == 1 }
        isLosing.value = false
        delay(1.5.seconds)

        val inTime = withTimeoutOrNull(5.seconds) {
            waiter.awaitEnded(never, inTime(50.milliseconds))
            stranded.join()
        }

        stranded.cancel()
        assertEquals(Unit, inTime, "a wait went on past its limit")
        eventually { !waiter.isRunning }
    }
}
