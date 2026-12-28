package com.fromwau.kern.logger

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

/** When a config that another replaced ends, and with it its removed sinks. */
class DeliveryTest {
    private val ended = mutableListOf<Int>()
    private val later = TimeSource.Monotonic.markNow() + 1.minutes

    /** [count] configs, each replaced by the next, and the last still in force. */
    private fun replaced(count: Int, first: Delivery): List<Delivery> {
        val all = mutableListOf(first)
        repeat(count) { index ->
            val next = Delivery(LoggerConfig(emptyList()), emptyList())
            next.follow(all.last())
            all.last().retire(later) { ended += index }
            all += next
        }
        return all
    }

    private fun delivery() = Delivery(LoggerConfig(emptyList()), emptyList())

    @Test
    fun `thousands of configs that wait for one log call all end in order once it is done`() {
        val first = delivery().apply { enter() }
        val _ = replaced(20_000, first)
        assertEquals(emptyList(), ended.toList())

        first.exit()

        assertEquals(List(20_000) { it }, ended.toList())
    }

    @Test
    fun `a config ended though a log call still sends through it ends once and lets the next one end`() {
        val first = delivery().apply { enter() }
        val _ = replaced(2, first)

        first.end()
        first.exit()

        assertEquals(listOf(0, 1), ended.toList())
    }

    @Test
    fun `what a config found no room for as it ended is done later and once`() {
        val delivery = Delivery(LoggerConfig(emptyList()), emptyList())
        var tries = 0

        delivery.retire(TimeSource.Monotonic.markNow()) { if (++tries == 1) error("no room") }

        assertEquals(true to true, delivery.ended.isCompleted to delivery.isUnfinished)
        repeat(2) { delivery.finish() }
        assertEquals(2 to false, tries to delivery.isUnfinished)
    }

    @Test
    fun `a config whose end throws still lets the next one end`() {
        val first = delivery()
        val second = delivery()
        first.enter()
        second.follow(first)
        first.retire(later) { throw IllegalStateException("no room") }
        delivery().follow(second)
        second.retire(later) { ended += 1 }

        first.exit()

        assertEquals(listOf(1), ended.toList())
    }
}
