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
        drain { drained = it }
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

        val _ = assertFailsWith<RanOut> { queue.drain { throw RanOut() } }

        assertEquals(listOf("a", "b"), queue.drained().messages())
    }

    @Test
    fun `a log call knows that its entry is queued or counted as dropped`() {
        val queue = queue(DropPolicy.LeastSevere, "a", "b")
        val sent = Sent(writer = null)

        assertEquals(Offered.Outcome.DroppedFirst, queue.offer(entry("c", LogLevel.DEBUG), sent = sent))
        assertEquals(1, sent.next)
        assertEquals(Offered.Outcome.Dropped, queue.offer(entry("d", LogLevel.ERROR), sent = sent))
        assertEquals(2, sent.next)
        assertEquals(listOf("b", "d"), queue.drained().messages())
    }
}
