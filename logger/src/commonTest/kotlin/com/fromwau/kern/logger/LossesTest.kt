package com.fromwau.kern.logger

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** What a sink lost, and what its warnings say of it. */
class LossesTest {
    private val losses = Losses()

    private fun lose(cause: DropCause, vararg seconds: Int) =
        losses.count(cause, seconds.map { testEntry("$it").copy(timestamp = testTime + it.seconds) })

    private fun gap(count: Long, from: Int, to: Int) =
        Untold(Gap(count, testTime + from.seconds, testTime + to.seconds))

    private fun toTell(): Untold? = losses.toTell(losses.isCountBroken)

    @Test
    fun `each cause has a count of its own and one without any is left out`() {
        lose(DropCause.FAILED, 1, 2)
        losses.count(DropCause.QUEUE_FULL, 3, testTime, testTime)
        losses.count(DropCause.CLOSED, 0, testTime, testTime)

        assertEquals(mapOf(DropCause.QUEUE_FULL to 3L, DropCause.FAILED to 2L), losses.toMap())
        assertEquals(5, losses.total)
        assertEquals(2, losses[DropCause.FAILED])
    }

    @Test
    fun `nothing lost leaves nothing to tell`() {
        assertNull(toTell())
    }

    @Test
    fun `a warning that was not written is told again with what was lost since`() {
        lose(DropCause.FAILED, 1, 3)
        assertEquals(gap(2, from = 1, to = 3), toTell())
        lose(DropCause.CLOSED, 7)

        assertEquals(gap(3, from = 1, to = 7), toTell())
    }

    @Test
    fun `a warning that was written leaves what was lost since it was made`() {
        lose(DropCause.FAILED, 1, 3)
        val told = toTell()!!
        lose(DropCause.CLOSED, 7)

        losses.written(told)

        assertEquals(gap(1, from = 7, to = 7), toTell())
        assertEquals(3, losses.total)
    }

    @Test
    fun `a warning that turns out not to be written is told again`() {
        lose(DropCause.FAILED, 1, 3)
        losses.written(toTell()!!)
        assertNull(toTell())

        losses.notWritten(2, hadNoRoom = false, testTime + 5.seconds)

        assertEquals(gap(2, from = 5, to = 5), toTell())
        assertEquals(2, losses.total)
    }

    @Test
    fun `a log call without room is told of beside the entries counted and once`() {
        losses.noteNoRoom()
        assertEquals(Untold(counted = null, hadNoRoom = true), toTell())
        lose(DropCause.FAILED, 1)
        val told = toTell()!!
        assertEquals(gap(1, from = 1, to = 1).copy(hadNoRoom = true), told)

        losses.written(told)

        assertNull(toTell())
        assertTrue(losses.hadNoRoom)
        assertEquals(1, losses.total)
    }

    @Test
    fun `a log call without room since a warning was made is told of after that`() {
        losses.noteNoRoom()
        val told = toTell()!!
        losses.noteNoRoom()

        losses.written(told)

        assertEquals(Untold(counted = null, hadNoRoom = true), toTell())
    }

    @Test
    fun `a broken count is told of once and then with what was lost since`() {
        losses.isCountBroken = true
        val told = toTell()!!
        assertEquals(Untold(counted = null, isCountBroken = true), told)
        losses.written(told)
        assertNull(toTell())

        lose(DropCause.FAILED, 1)

        assertEquals(gap(1, from = 1, to = 1).copy(isCountBroken = true), toTell())
    }

    @Test
    fun `a warning without a number that turns out not to be written is told again`() {
        losses.noteNoRoom()
        losses.written(toTell()!!)
        losses.notWritten(count = null, hadNoRoom = true, testTime)
        assertEquals(Untold(counted = null, hadNoRoom = true), toTell())

        losses.isCountBroken = true
        losses.written(toTell()!!)
        losses.notWritten(count = null, hadNoRoom = true, testTime)

        assertEquals(Untold(counted = null, hadNoRoom = true, isCountBroken = true), toTell())
    }

    @Test
    fun `a count that breaks off stays broken though others after it get to their end`() {
        losses.counting { lose(DropCause.FAILED, 1) }
        assertFalse(losses.isCountBroken)

        repeat(2) {
            val _ = assertFailsWith<IllegalStateException> { losses.counting { error("no room") } }
            assertTrue(losses.isCountBroken)
        }
        losses.counting { lose(DropCause.FAILED, 2) }

        assertTrue(losses.isCountBroken)
    }
}
