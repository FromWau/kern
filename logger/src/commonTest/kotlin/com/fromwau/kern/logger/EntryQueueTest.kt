package com.fromwau.kern.logger

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock

class EntryQueueTest {
    private class RanOut : Error("ran out")

    private fun queue(drop: DropPolicy, vararg messages: String): EntryQueue {
        val queue = EntryQueue(capacity = messages.size, drop)
        messages.forEachIndexed { index, message ->
            val level = if (index % 2 == 0) LogLevel.INFO else LogLevel.WARN
            val _ = queue.offer(entry(message, level))
        }
        return queue
    }

    private fun entry(message: String, level: LogLevel = LogLevel.INFO) =
        LogEntry(Clock.System.now(), "app", level, message)

    private fun EntryQueue.drained(): List<LogEntry> {
        var drained = emptyList<LogEntry>()
        drain { entries -> drained = entries }
        return drained
    }

    private fun List<LogEntry>.messages() = map { it.message }

    @Test
    fun `the worker is woken again while none of the entries behind it is taken`() {
        val queue = EntryQueue(capacity = 10, DropPolicy.LeastSevere)
        assertTrue(queue.isIdle())

        val outcomes = List(5) { queue.offer(entry("$it")) }

        val woken = outcomes.map { it == Offered.Outcome.ForIdleWorker }
        assertEquals(listOf(true, true, false, true, false), woken)
        val _ = queue.take(limit = 1)
        assertEquals(Offered.Outcome.Queued, queue.offer(entry("while it runs")))
    }

    @Test
    fun `a drain gives all that waits and leaves nothing in the queue`() {
        val queue = queue(DropPolicy.Newest, "a", "b")

        assertEquals(listOf("a", "b"), queue.drained().messages())
        assertEquals(0, queue.size)
        assertFalse(queue.isCountBroken)
    }

    @Test
    fun `a drain that breaks off as its entries are counted says for good that the count is broken`() {
        val queue = queue(DropPolicy.Newest, "a", "b")

        val _ = assertFailsWith<RanOut> { queue.drain { throw RanOut() } }
        assertTrue(queue.isCountBroken)
        val _ = queue.offer(entry("c"))
        val _ = assertFailsWith<RanOut> { queue.drain { throw RanOut() } }
        val _ = queue.offer(entry("d"))

        assertEquals(listOf("d"), queue.drained().messages())
        assertTrue(queue.isCountBroken)
    }

    @Test
    fun `drops whose count breaks off say for good that the count is broken`() {
        val queue = queue(DropPolicy.Newest, "a")
        val _ = queue.offer(entry("dropped"))

        repeat(2) {
            val _ = assertFailsWith<RanOut> { queue.takeDropped { throw RanOut() } }
            assertTrue(queue.isCountBroken)
        }
        queue.takeDropped {}

        assertTrue(queue.isCountBroken)
    }

    @Test
    fun `entries dropped by a full queue and by an ended one are told apart`() {
        val queue = queue(DropPolicy.Newest, "a")
        val _ = queue.offer(entry("full"))
        assertEquals(1, queue.end())
        val _ = queue.offer(entry("late"))
        val dropped = mutableListOf<Pair<Long, Long>>()

        repeat(2) { queue.takeDropped { dropped += it.full to it.atEnd } }

        assertEquals(listOf(1L to 2L), dropped)
        assertFalse(queue.isCountBroken)
    }

    /** What a log call still owes once this queue was offered an entry, where it owes 7 once the queue has that. */
    private fun EntryQueue.owedAfterOffer(level: LogLevel = LogLevel.INFO): Int {
        val at = intArrayOf(OWED_TO_ALL, 7)
        val _ = offer(entry("new", level), mayWait = false, at = at)
        return at[0]
    }

    @Test
    fun `a log call owes an entry no more once the queue has it or has dropped it`() {
        val owed = mapOf(
            "queued" to EntryQueue(capacity = 1, DropPolicy.Newest).owedAfterOffer(),
            "dropped" to queue(DropPolicy.Newest, "a").owedAfterOffer(),
            "in place of the oldest" to queue(DropPolicy.Oldest, "a").owedAfterOffer(),
            "less severe than all" to queue(DropPolicy.LeastSevere, "a").owedAfterOffer(LogLevel.DEBUG),
            "after the end" to EntryQueue(capacity = 1, DropPolicy.Newest).also { it.refuse() }.owedAfterOffer(),
        )

        assertEquals(owed.mapValues { 7 }, owed)
    }
}
