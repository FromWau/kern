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
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.time.measureTime
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class WaiterThreadedTest {
    private val starts = atomic(0)
    private val threads = atomic(0)
    private val isRefusing = atomic(false)
    private val isLosing = atomic(false)

    /**
     * Counts what is run on it, and in [threads] what still runs. Throws instead while [isRefusing], and forgets it
     * while [isLosing].
     */
    private inner class Counting : CoroutineDispatcher() {
        private val behind = sinkDispatcher()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            starts.incrementAndGet()
            if (isRefusing.value) error("no thread")
            if (isLosing.value) return
            behind.dispatch(
                context,
                Runnable {
                    threads.incrementAndGet()
                    try {
                        block.run()
                    } finally {
                        threads.decrementAndGet()
                    }
                },
            )
        }
    }

    private val waiter = Waiter { Counting() }
    private val never = Job()

    private fun inTime(limit: Duration) = TimeSource.Monotonic.markNow() + limit

    private fun test(body: suspend CoroutineScope.() -> Unit) = runTest { withContext(Dispatchers.Default) { body() } }

    @Test
    fun `one thread stays to end every wait at its own limit and then itself`() = test {
        val long = List(200) { launch { waiter.awaitEnded(never, inTime(1.minutes)) } }
        // Each asks for a thread twice, the second time for one to go on where the first ended halfway.
        eventually(30.seconds) { waiter.waiting == 200 && starts.value == 400 && threads.value == 1 }

        val short = List(200) { index ->
            launch {
                val limit = (100 + index % 10 * 20).milliseconds
                val took = measureTime { waiter.awaitEnded(never, inTime(limit)) }
                assertTrue(took >= limit, "$took of $limit")
            }
        }
        short.joinAll()
        // The long waits go on, so a slow machine has all the time it needs to look.
        eventually(30.seconds) { waiter.waiting == 200 && starts.value == 800 && threads.value == 1 }

        long.forEach { it.cancelAndJoin() }
        eventually { !waiter.isRunning && threads.value == 0 }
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
    fun `a wait ends with its job`() = test {
        val job = Job()
        val wait = launch { waiter.awaitEnded(job, inTime(1.minutes)) }
        eventually { waiter.waiting == 1 }
        assertTrue(wait.isActive)
        assertTrue(job.complete())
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
    fun `a wait that gets no thread leaves those under way their whole time`() = test {
        val limit = 300.milliseconds
        val earlier = async { measureTime { waiter.awaitEnded(never, inTime(limit)) } }
        eventually { waiter.waiting == 1 && waiter.isRunning }
        isRefusing.value = true

        assertTrue(measureTime { waiter.awaitEnded(never, inTime(1.minutes)) } < 5.seconds)

        val took = earlier.await()
        assertTrue(took >= limit && took < 5.seconds, "$took")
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
    fun `a wait is over in time though a full heap ended its own thread halfway`() = test {
        val isFirst = atomic(true)
        val dispatcher = FailingDispatcher({ isFirst.compareAndSet(expect = true, update = false) }, {})
        val waiter = Waiter { dispatcher }

        val inTime = withTimeoutOrNull(5.seconds) { waiter.awaitEnded(never, inTime(50.milliseconds)) }

        assertEquals(Unit, inTime, "the wait went on past its limit")
    }

    /** A mark that fails the first looks at it once it has passed, right before the wait for it is to end. */
    private class FailingAtFirst(private val mark: TimeMark) : TimeMark by mark {
        val failuresLeft = atomic(3)

        override fun hasPassedNow(): Boolean {
            val hasPassed = mark.hasPassedNow()
            if (hasPassed && failuresLeft.getAndDecrement() > 0) error("full")
            return hasPassed
        }
    }

    @Test
    fun `a wait whose limit fails the first looks at it is ended all the same`() = test {
        listOf(Dispatchers.Default, Dispatchers.Unconfined).forEach { caller ->
            val limit = FailingAtFirst(inTime(50.milliseconds))

            val inTime = withTimeoutOrNull(5.seconds) {
                launch(caller) { waiter.awaitEnded(never, limit) }.join()
            }

            assertEquals(Unit, inTime, "the wait of a caller on $caller went on past its limit")
            assertTrue(limit.failuresLeft.value < 0)
        }
    }

    @Test
    fun `a caller for whom no thread can be had is resumed where its wait ended`() = test {
        val wait = launch(Dispatchers.Unconfined) { waiter.awaitEnded(never, inTime(300.milliseconds)) }
        eventually { waiter.isRunning && starts.value == 2 }
        isRefusing.value = true

        val inTime = withTimeoutOrNull(5.seconds) { wait.join() }

        wait.cancel()
        assertEquals(Unit, inTime, "the wait went on past its limit")
        assertEquals(3, starts.value)
    }

    @Test
    fun `a caller resumed on a thread of its own is resumed again where a full heap ended that thread`() = test {
        val wait = launch(Dispatchers.Unconfined) { waiter.awaitEnded(never, inTime(300.milliseconds)) }
        eventually { waiter.isRunning && starts.value == 2 }
        isLosing.value = true
        eventually { starts.value > 2 }
        isLosing.value = false

        val inTime = withTimeoutOrNull(5.seconds) { wait.join() }

        wait.cancel()
        assertEquals(Unit, inTime, "the wait went on past its limit")
        eventually { !waiter.isRunning && waiter.waiting == 0 }
    }

    @Test
    fun `a caller whose own dispatcher refuses to resume it holds up no other`() = test {
        val isFull = atomic(false)
        val refusing = FailingDispatcher({ isFull.value }, { error("no thread") })
        val limit = inTime(2.seconds)
        // Not of the test, which would wait for it: once refused it never ends.
        val ownScope = CoroutineScope(refusing + CoroutineExceptionHandler { _, _ -> })
        val _ = ownScope.launch { waiter.awaitEnded(never, limit) }
        val other = launch { waiter.awaitEnded(never, limit) }
        eventually { waiter.waiting == 2 && waiter.isRunning }
        isFull.value = true

        val inTime = withTimeoutOrNull(5.seconds) { other.join() }

        assertEquals(Unit, inTime, "the wait went on past its limit")
        eventually { !waiter.isRunning && waiter.waiting == 0 }
    }

    /** Has [next] begin at once while the thread of [stranded] is no more, and checks that both end at their limits. */
    private suspend fun assertServed(stranded: Job, next: Duration) {
        val inTime = withTimeoutOrNull(5.seconds) {
            waiter.awaitEnded(never, inTime(next))
            stranded.join()
        }

        stranded.cancel()
        assertEquals(Unit, inTime, "a wait went on past its limit")
        eventually { !waiter.isRunning && waiter.waiting == 0 }
    }

    @Test
    fun `a wait is over in time though a full heap ended the thread asked for just before`() = test {
        isLosing.value = true
        val stranded = launch { waiter.awaitEnded(never, inTime(50.milliseconds)) }
        eventually { waiter.waiting == 1 && starts.value == 2 }
        isLosing.value = false

        assertServed(stranded, next = 50.milliseconds)
    }

    /** A mark whose first wait takes its thread for good, or until [release]: only a wait asks whether it is ahead. */
    private class TakingThread(private val mark: TimeMark, private val release: Gate) : TimeMark by mark {
        val hasTaken = atomic(false)

        override fun hasNotPassedNow(): Boolean {
            if (hasTaken.compareAndSet(expect = false, update = true)) release.await(20.seconds)
            return mark.hasNotPassedNow()
        }
    }

    @Test
    fun `a wait is over in time though the thread never returns from a long one`() = test {
        val release = Gate()
        val limit = TakingThread(inTime(800.milliseconds), release)
        val stranded = launch { waiter.awaitEnded(never, limit) }
        eventually { limit.hasTaken.value }

        assertServed(stranded, next = 50.milliseconds)
        release.open()
    }
}
