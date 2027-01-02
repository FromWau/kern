package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

/** The queue's own answers to an offer, where a thread may wait. */
class EntryQueueThreadedTest {
    private val queue = EntryQueue(capacity = 1, drop = DropPolicy.Wait(1.seconds))

    private fun entry(message: String) = LogEntry(Instant.DISTANT_PAST, "app", LogLevel.INFO, message)

    /** How many entries the queue dropped since this last looked. */
    private fun EntryQueue.newlyDropped(): Long {
        var count = 0L
        takeDropped { dropped, _ -> count = dropped.count }
        return count
    }

    @Test
    fun `a second entry of one log call stays behind the first when other calls stopped waiting meanwhile`() {
        val _ = queue.offer(entry("queued"))
        val longAgo = TimeSource.Monotonic.markNow() - 2.seconds
        val other = assertIs<Offered.Waiting>(queue.offer(entry("other")))
        val report = assertIs<Offered.Waiting>(queue.offer(entry("report")))
        val _ = queue.awaitRoom(other, longAgo)
        assertEquals(Offered.Outcome.Dropped, queue.offer(entry("another call")))

        val own = assertIs<Offered.Waiting>(queue.offer(entry("entry"), behindOwn = true))

        val taken = List(3) { queue.take(limit = 1)!!.also(queue::settle).entries.single().message }
        assertEquals(listOf("another call", "report", "entry"), taken)
        assertEquals(Offered.Outcome.Queued, report.outcome)
        assertEquals(Offered.Outcome.Queued, own.outcome)
    }

    @Test
    fun `an entry whose wait is over does not pass one that got in line before it`() {
        val queue = EntryQueue(capacity = 2, drop = DropPolicy.Wait(1.seconds))
        val _ = queue.offer(entry("queued"))
        val _ = queue.offer(entry("queued too"))
        // A full heap can end the call of an entry in line, so that nobody waits for it.
        val lost = assertIs<Offered.Waiting>(queue.offer(entry("of a lost call")))
        val next = assertIs<Offered.Waiting>(queue.offer(entry("next")))

        val _ = queue.awaitRoom(next, TimeSource.Monotonic.markNow() - 2.seconds)

        val taken = generateSequence { queue.take(limit = 1)?.also(queue::settle)?.entries?.single()?.message }
        assertEquals(listOf("of a lost call", "next"), taken.toList())
        assertEquals(Offered.Outcome.DroppedFirst, lost.outcome)
        assertEquals(2L, queue.newlyDropped())
    }

    @Test
    fun `an entry offered to an ended queue is dropped but not for want of room`() {
        val _ = queue.offer(entry("queued"))
        val waiting = assertIs<Offered.Waiting>(queue.offer(entry("waiting")))

        assertEquals(2, queue.end())

        assertEquals(Offered.Outcome.DroppedAtEnd, waiting.outcome)
        assertEquals(2L, queue.newlyDropped())
        assertEquals(Offered.Outcome.DroppedAtEnd, queue.offer(entry("late")))
        assertEquals(1L, queue.newlyDropped())
    }

    @Test
    fun `a count under way does not look broken to another thread`() = runTest {
        val queue = EntryQueue(capacity = 1, drop = DropPolicy.Newest)
        repeat(2) { val _ = queue.offer(entry("$it")) }
        val isCounting = atomic(false)
        val gate = Gate()
        val step = launch(Dispatchers.IO) {
            queue.takeDropped { _, _ ->
                isCounting.value = true
                gate.await()
            }
        }
        eventually { isCounting.value }

        val isLooking = atomic(false)
        val isBroken = async(Dispatchers.IO) {
            isLooking.value = true
            queue.isCountBroken
        }
        eventually { isLooking.value }
        // For the look itself, which waits for the count.
        realDelay(100.milliseconds)
        gate.open()
        step.join()

        assertFalse(isBroken.await())
    }
}
