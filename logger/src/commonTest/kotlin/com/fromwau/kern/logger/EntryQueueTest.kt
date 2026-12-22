package com.fromwau.kern.logger

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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

    private fun List<LogEntry>.messages() = map { it.message }

    @Test
    fun `a take that fails halfway leaves every entry in the queue`() {
        val queue = queue(DropPolicy.Newest, "a", "b", "c", "d")
        takesLeft = 2

        val _ = assertFailsWith<RanOut> { queue.take(limit = 4) }

        assertEquals(4, queue.size)
        takesLeft = Int.MAX_VALUE
        assertEquals(listOf("a", "b", "c"), queue.take(limit = 3)?.entries?.messages())
        assertEquals(listOf("d"), queue.drain().messages())
    }

    @Test
    fun `a drain that fails halfway leaves every entry in the queue`() {
        val queue = queue(DropPolicy.Newest, "a", "b", "c", "d")
        takesLeft = 2

        val _ = assertFailsWith<RanOut> { queue.drain() }

        takesLeft = Int.MAX_VALUE
        assertEquals(listOf("a", "b", "c", "d"), queue.drain().messages())
        assertEquals(0, queue.size)
    }
}
