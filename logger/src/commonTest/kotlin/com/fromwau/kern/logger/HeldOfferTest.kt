package com.fromwau.kern.logger

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** What a held entry counts as where the offer of it breaks off between two sinks. */
class HeldOfferTest {
    private val sent = Sent(writer = null)
    private var levels = TagLevels(emptyList())

    /** Offers to sinks that take the entry where [takes] says so, and breaks off before the one at [place]. */
    private fun breakOffBefore(place: Int, takes: List<Boolean>) = sent.offerHeld {
        levels = TagLevels(takes.map { SinkConfig(if (it) LogLevel.INFO else LogLevel.ERROR) })
        val row = levels.of("app").noRoomRow(LogLevel.INFO.severity, writer = -1)
        sent.startWith(levels.noRoom.cells, row)
        sent.at[Sent.At.FIRST_TAKER] = takes.indexOf(true)
        sent.at[Sent.At.NEXT] = place
        error("no room")
    }

    private val counted: List<Int>
        get() = List(3) { levels.noRoom.lostTo(it) }

    @Test
    fun `it counts for the sinks still without it once one has it`() {
        breakOffBefore(place = 1, takes = listOf(true, true, true))

        assertEquals(listOf(0, 1, 1), counted)
    }

    @Test
    fun `it counts for no sink once all have it`() {
        breakOffBefore(place = Sent.At.ALL, takes = listOf(true, true, true))

        assertEquals(listOf(0, 0, 0), counted)
    }

    @Test
    fun `it stays held where every sink it passed does not take it`() {
        val _ = assertFailsWith<IllegalStateException> { breakOffBefore(place = 1, takes = listOf(false, true, true)) }

        assertEquals(listOf(0, 0, 0), counted)
    }

    @Test
    fun `it stays held where it was offered to no sink yet`() {
        val _ = assertFailsWith<IllegalStateException> { sent.offerHeld { error("no room") } }
        val _ = assertFailsWith<IllegalStateException> { breakOffBefore(place = 0, takes = listOf(true, true, true)) }

        assertEquals(listOf(0, 0, 0), counted)
    }
}
