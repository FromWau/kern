package com.fromwau.kern.logger

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/** What moves entries in or out of an [EntryQueue], each to be broken off at any call it makes. */
internal enum class QueueStep(val drop: DropPolicy = DropPolicy.Newest) {
    TAKE_ALL,
    TAKE_ONE,
    DRAIN,
    REPLACE_OLDEST(DropPolicy.Oldest),
    REPLACE_LEAST_SEVERE(DropPolicy.LeastSevere),
}

/** A full queue of four entries for one try of [step]. All of that is made ahead, as the try may have no room. */
internal class TriedStep(private val step: QueueStep) {
    private val queue = EntryQueue(capacity = 4, step.drop)
    private val offered = entry("e", LogLevel.ERROR)
    private var drained = emptyList<LogEntry>()
    private val draining: (List<LogEntry>) -> Unit = { entries -> drained = entries }

    init {
        listOf("a", "b", "c", "d").forEachIndexed { index, message ->
            val _ = queue.offer(entry(message, if (index % 2 == 0) LogLevel.INFO else LogLevel.WARN))
        }
    }

    private fun entry(message: String, level: LogLevel) =
        LogEntry(Instant.fromEpochSeconds(1), "app", level, message)

    fun run() {
        val _ = when (step) {
            QueueStep.TAKE_ALL -> queue.take(limit = 4)
            QueueStep.TAKE_ONE -> queue.take(limit = 1)
            QueueStep.DRAIN -> queue.drain(draining)
            QueueStep.REPLACE_OLDEST, QueueStep.REPLACE_LEAST_SEVERE -> queue.offer(offered)
        }
    }

    /**
     * Checks that each entry is in the queue, with whoever took it or counted as dropped, and in one place only. Only a
     * drain may leave them nowhere, and the queue then says that the count is broken.
     */
    fun assertNoneLost(tried: String) {
        val isCountBroken = queue.isCountBroken
        var dropped = 0L
        queue.takeDropped { gap, _ -> dropped = gap.count }
        val inHand = drained + queue.unsettledBatch?.entries.orEmpty()
        val size = queue.size
        var left = emptyList<LogEntry>()
        queue.drain { entries -> left = entries }
        val messages = (inHand + left).map { it.message }

        assertEquals(messages.size - drained.size, size, "$step, $tried")
        if (isCountBroken) {
            assertEquals(QueueStep.DRAIN, step, "$tried: has a broken count")
            assertEquals(messages.distinct(), messages, "$step, $tried")
            return
        }
        // The one offered is not counted here where it was not queued: its log call notes that.
        val isQueued = "e" in messages
        val expected = listOf("a", "b", "c", "d").drop(dropped.toInt()) + listOfNotNull("e".takeIf { isQueued })
        assertEquals(expected, messages, "$step, $tried: $dropped dropped")
        assertTrue(dropped <= 1 && (!isQueued || dropped == 1L), "$step, $tried: $dropped dropped")
    }
}
