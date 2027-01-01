package com.fromwau.kern.logger

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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
        drain(LongArray(1), 0) { entries ->
            drained = entries
            0
        }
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
    fun `a drain whose entries could not be counted leaves them in the queue`() {
        val queue = queue(DropPolicy.Newest, "a", "b")

        val lost = LongArray(1)

        val _ = assertFailsWith<RanOut> { queue.drain(lost, 0) { throw RanOut() } }

        assertEquals(0L, lost[0])
        assertEquals(listOf("a", "b"), queue.drained().messages())
    }

    @Test
    fun `a drain puts its count at the place it was given and leaves nothing in the queue`() {
        val queue = queue(DropPolicy.Newest, "a", "b")
        val lost = longArrayOf(5, 7)

        queue.drain(lost, 1) { entries -> lost[1] + entries.size }

        assertEquals(listOf(5L, 9L), lost.toList())
        assertEquals(0, queue.size)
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
