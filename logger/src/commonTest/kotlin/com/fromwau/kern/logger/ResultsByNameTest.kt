package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertError
import kotlin.test.Test
import kotlin.test.assertEquals

class ResultsByNameTest {
    private val full: SinkError = SinkError.Dropped(Thrown(IllegalStateException("disk full")))

    @Test
    fun `two sinks of a name timed out are one TimedOut with both counts`() {
        val pending = pendingByName(listOf(Named("file", Pending.TimedOut(2)), Named("file", Pending.TimedOut(3))))

        assertEquals(mapOf("file" to Pending.TimedOut(5)), pending)
    }

    @Test
    fun `two sinks of a name that gave up are one GaveUp with both counts and the first error`() {
        val pending = pendingByName(
            listOf(Named("file", Pending.GaveUp(2, refused)), Named("file", Pending.GaveUp(3, full))),
        )

        assertEquals(mapOf("file" to Pending.GaveUp(5, refused)), pending)
    }

    @Test
    fun `a sink that gave up and one of the same name that timed out are one GaveUp with its error`() {
        val gaveUpFirst = pendingByName(
            listOf(Named("file", Pending.GaveUp(2, refused)), Named("file", Pending.TimedOut(3))),
        )
        val timedOutFirst = pendingByName(
            listOf(Named("file", Pending.TimedOut(3)), Named("file", Pending.GaveUp(2, refused))),
        )

        assertEquals(mapOf("file" to Pending.GaveUp(5, refused)), gaveUpFirst)
        assertEquals(mapOf("file" to Pending.GaveUp(5, refused)), timedOutFirst)
    }

    @Test
    fun `the losses of every sink of a name add up and other names stay apart in the order they came`() {
        val lost = lostByName(
            listOf(
                Named("debug", SinkError.Lost(2)),
                Named("file", SinkError.Lost(1)),
                Named("debug", SinkError.Lost(3, refused)),
                Named("file", SinkError.Lost(4)),
                Named("debug", SinkError.Lost(5, full)),
            ),
        )

        assertEquals(mapOf("debug" to SinkError.Lost(10, refused), "file" to SinkError.Lost(5)), lost)
        assertEquals(listOf("debug", "file"), lost.keys.toList())
    }

    @Test
    fun `the losses of a name have no count where one of them has none and say that one had no room`() {
        val lost = lostByName(
            listOf(
                Named("file", SinkError.Lost(2, refused)),
                Named("file", SinkError.Lost(null, hadNoRoom = true)),
                Named("debug", SinkError.Lost(1)),
                Named("debug", SinkError.Lost(0, hadNoRoom = true)),
            ),
        )

        val file = SinkError.Lost(null, refused, hadNoRoom = true)
        assertEquals(mapOf("file" to file, "debug" to SinkError.Lost(1, hadNoRoom = true)), lost)
    }

    @Test
    fun `a close error of a sink that only had no room or has no count is kept`() {
        val noRoom = SinkError.Lost(0, hadNoRoom = true)
        val unknown = SinkError.Lost(null, hadNoRoom = true)

        assertEquals(listOf<SinkError>(noRoom), foldCloseErrors(listOf(noRoom)))
        assertEquals(listOf<SinkError>(unknown), foldCloseErrors(listOf(SinkError.Lost(3), unknown)))
    }

    @Test
    fun `the close errors of a name keep one TimedOut and one Lost summed and every other error once in order`() {
        val closed = closeResult(
            listOf(
                Named("file", listOf(SinkError.TimedOut(2))),
                Named("console", emptyList()),
                Named("file", listOf(full, SinkError.TimedOut(1), SinkError.Lost(3))),
                Named("file", listOf(SinkError.ClosedAlready, SinkError.Lost(4))),
                Named("file", listOf(full, SinkError.ClosedAlready)),
            ),
        )

        val file = listOf(SinkError.TimedOut(3), full, SinkError.ClosedAlready, SinkError.Lost(7))
        assertEquals(Err(CloseError.Failed(mapOf("file" to file))), closed)
    }

    @Test
    fun `a Rejected and a Dropped with the same reason are both kept and each once`() {
        val reason = Thrown(IllegalStateException("too large"))
        val rejected = SinkError.Rejected(reason)
        val dropped = SinkError.Dropped(reason)

        val folded = foldCloseErrors(listOf(rejected, dropped, SinkError.Rejected(reason), SinkError.Dropped(reason)))

        assertEquals(listOf(rejected, dropped), folded)
    }

    @Test
    fun `close errors list each name once in the order the names first came`() {
        val closed = closeResult(
            listOf(
                Named("file", listOf(SinkError.Lost(1))),
                Named("debug", listOf(SinkError.Lost(2))),
                Named("file", listOf(SinkError.Lost(3))),
            ),
        )

        val expected = mapOf("file" to listOf(SinkError.Lost(4)), "debug" to listOf(SinkError.Lost(2)))
        assertEquals(Err(CloseError.Failed(expected)), closed)
        assertEquals(listOf("file", "debug"), closed.assertError<CloseError>().errors.keys.toList())
    }

    @Test
    fun `close is Ok when no sink of any name has an error`() {
        assertEquals(Ok(Unit), closeResult(listOf(Named("file", emptyList()), Named("file", emptyList()))))
    }

    @Test
    fun `an error reported in a new wrapper each time is listed once`() {
        val thrown = IllegalStateException("disk full")
        val errors = List(3) { SinkError.Dropped(Thrown(thrown)) }

        assertEquals(listOf<SinkError>(errors.first()), foldCloseErrors(errors))
    }
}
