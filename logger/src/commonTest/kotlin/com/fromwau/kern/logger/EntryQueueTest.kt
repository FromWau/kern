@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Clock

/** A step that fails halfway, as on a full stack or heap, leaves every entry in the queue or with whoever took it. */
class EntryQueueTest {
    private class RanOut : Error("ran out")

    private var takesLeft = Int.MAX_VALUE
    private var isCountFailing = false

    private fun queue(drop: DropPolicy, vararg messages: String): EntryQueue {
        val queue = EntryQueue(
            capacity = messages.size,
            drop = drop,
            onDropped = { if (isCountFailing) throw RanOut() },
            onTaking = { if (takesLeft-- == 0) throw RanOut() },
        )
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
        val queue = EntryQueue(capacity = 10, DropPolicy.LeastSevere, onDropped = {})
        assertTrue(queue.isIdle())

        val outcomes = List(5) { queue.offer(entry("$it")) }

        val woken = outcomes.map { it == Offered.Outcome.ForIdleWorker }
        assertEquals(listOf(true, true, false, true, false), woken)
        val _ = queue.take(limit = 1)
        assertEquals(Offered.Outcome.Queued, queue.offer(entry("while it runs")))
    }

    @Test
    fun `a take that fails halfway leaves every entry in the queue`() {
        val queue = queue(DropPolicy.Newest, "a", "b", "c", "d")
        takesLeft = 2

        val _ = assertFailsWith<RanOut> { queue.take(limit = 4) }

        assertEquals(4, queue.size)
        takesLeft = Int.MAX_VALUE
        assertEquals(listOf("a", "b", "c"), queue.take(limit = 3)?.entries?.load()?.messages())
        assertEquals(listOf("d"), queue.drained().messages())
    }

    @Test
    fun `a take of one entry that fails leaves it in the queue`() {
        val queue = queue(DropPolicy.Newest, "a", "b")
        takesLeft = 0

        val _ = assertFailsWith<RanOut> { queue.take(limit = 1) }

        takesLeft = Int.MAX_VALUE
        assertEquals(listOf("a"), queue.take(limit = 1)?.entries?.load()?.messages())
        assertEquals(listOf("b"), queue.drained().messages())
    }

    @Test
    fun `a drain that fails halfway leaves every entry in the queue`() {
        val queue = queue(DropPolicy.Newest, "a", "b", "c", "d")
        takesLeft = 2

        val _ = assertFailsWith<RanOut> { queue.drained() }

        takesLeft = Int.MAX_VALUE
        assertEquals(listOf("a", "b", "c", "d"), queue.drained().messages())
        assertEquals(0, queue.size)
    }

    @Test
    fun `a drain whose entries could not be counted leaves them in the queue`() {
        val queue = queue(DropPolicy.Newest, "a", "b")

        val _ = assertFailsWith<RanOut> { queue.drain { throw RanOut() } }

        assertEquals(listOf("a", "b"), queue.drained().messages())
    }

    @Test
    fun `an entry whose drop could not be counted stays in the queue`() {
        listOf(DropPolicy.Oldest, DropPolicy.LeastSevere).forEach { drop ->
            val queue = queue(drop, "a", "b")
            isCountFailing = true
            val _ = assertFailsWith<RanOut> { queue.offer(entry("c", LogLevel.ERROR)) }
            isCountFailing = false

            assertEquals(listOf("a", "b"), queue.drained().messages(), "$drop")
        }
    }

    @Test
    fun `a log call knows that its entry is queued or counted as dropped and that a failed one is not`() {
        val queue = queue(DropPolicy.LeastSevere, "a", "b")
        val sent = Sent()

        assertEquals(Offered.Outcome.DroppedFirst, queue.offer(entry("c", LogLevel.DEBUG), sent = sent))
        assertEquals(1, sent.next)
        assertEquals(Offered.Outcome.Dropped, queue.offer(entry("d", LogLevel.ERROR), sent = sent))
        assertEquals(2, sent.next)
        isCountFailing = true
        val _ = assertFailsWith<RanOut> { queue.offer(entry("e", LogLevel.ERROR), sent = sent) }

        assertEquals(2, sent.next)
        assertEquals(listOf("b", "d"), queue.drained().messages())
    }
}
