package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.test.runTest

/** What a sink says of log calls that had no room, and of a count that broke off. */
class NoRoomMarksTest {
    private val reports = Reports()
    private val logger = testLogger(reports)
    private val refusedCall = Err(refused)

    @AfterTest
    fun cleanup() = logger.removeAll()

    /** Notes a log call at [level] that had no room. */
    private fun note(level: LogLevel) = raise(logger.noRoomAt, level.severity)

    private val InstalledSink.hadNoRoom: Boolean
        get() = health.value.hadNoRoom

    @Test
    fun `a log call without room is noted by each sink that takes its level for some tag`() {
        val byLevel = logger.addOrFail(Recorder("by level"), SinkConfig(LogLevel.INFO))
        val byTag = logger.addOrFail(
            Recorder("by tag"),
            SinkConfig(LogLevel.ERROR, tags = mapOf("net" to LogLevel.DEBUG)),
        )
        val tooSevere = logger.addOrFail(Recorder("too severe"), SinkConfig(LogLevel.WARN))

        note(LogLevel.VERBOSE)
        note(LogLevel.OFF)
        assertEquals(List(3) { false }, listOf(byLevel, byTag, tooSevere).map { it.hadNoRoom })

        note(LogLevel.DEBUG)
        assertEquals(listOf(false, true, false), listOf(byLevel, byTag, tooSevere).map { it.hadNoRoom })

        note(LogLevel.INFO)
        assertEquals(listOf(true, true, false), listOf(byLevel, byTag, tooSevere).map { it.hadNoRoom })
    }

    @Test
    fun `a sink keeps what it noted as others come and go and a new one begins without`() = runTest {
        val sink = Recorder("kept")
        val installed = logger.addOrFail(sink)
        note(LogLevel.INFO)

        val added = logger.addOrFail(Recorder("added"))
        assertEquals(SinkHealth(), added.health.value)
        logger.configureHere { it.copy(sinks = it.sinks.filter { kept -> kept.sink === sink }) }.assertSuccess()

        assertEquals(SinkHealth(hadNoRoom = true), installed.health.value)
    }

    @Test
    fun `a sink looks at the levels it takes now`() {
        val sink = Recorder()
        val installed = logger.addOrFail(sink, SinkConfig(LogLevel.ERROR))
        fun take(level: LogLevel) = logger
            .configureHere { LoggerConfig(listOf(ConfiguredSink(sink, SinkConfig(level))), it.onReport) }
            .assertSuccess()

        note(LogLevel.DEBUG)
        take(LogLevel.DEBUG)
        assertEquals(SinkHealth(), installed.health.value)
        take(LogLevel.ERROR)
        note(LogLevel.DEBUG)
        assertEquals(SinkHealth(), installed.health.value)
        take(LogLevel.DEBUG)
        note(LogLevel.DEBUG)

        assertEquals(SinkHealth(hadNoRoom = true), installed.health.value)
    }

    @Test
    fun `a log call without room between the two halves of a change is noted under both configs`() {
        val changes = listOf(LogLevel.DEBUG to LogLevel.ERROR, LogLevel.ERROR to LogLevel.DEBUG)
        for ((val before = first, val after = second) in changes) {
            val marks = IntArray(Severity.OFF + 1)
            val books = booksWith(NoRoomMarks(marks, IntArray(1), before.severity))

            books.lookForNoRoomFrom(after.severity, isToWiden = true)
            raise(marks, Severity.INFO)
            books.lookForNoRoomFrom(after.severity, isToWiden = false)

            assertTrue(books.healthNow.hadNoRoom, "from $before to $after")
        }
    }

    @Test
    fun `a flush and a close report a sink that had no room though it counted nothing`() = runTest {
        val installed = logger.addOrFail(Recorder())
        note(LogLevel.INFO)
        val lost = SinkError.Lost(0, hadNoRoom = true)

        assertEquals(Err(FlushError.Lost(mapOf(installed.name to lost), emptyMap())), logger.awaitFlushed())
        assertEquals(installed.closeFailed(lost), logger.awaitClosed())
    }

    @Test
    fun `a removed sink that had no room says so as it ends`() = runTest {
        val installed = logger.addOrFail(Recorder("removed"))
        note(LogLevel.INFO)

        logger.removeAll()
        eventually { installed.isDone }

        eventually { reports.isNotEmpty() }
        val told = "kern.logger: sink \"removed\" was removed and closed: " +
            "entries may be lost, as the stack or the memory was full"
        assertEquals(listOf(told), reports.toList())
    }

    // The texts

    private val gap = Gap(312, testTime, testTime + 3.seconds)

    private fun textOf(untold: Untold) = gapEntry(untold).let { it.message to it.fields }

    @Test
    fun `a warning says how many were dropped and whether there may be more`() {
        val dropped = "dropped 312 entries this sink did not take, logged ${gap.span()}"

        assertEquals(dropped to mapOf<String, Any?>("dropped" to 312L), textOf(Untold(gap)))
        assertEquals(
            "$dropped, and may have lost more, as the stack or the memory was full" to
                mapOf<String, Any?>("dropped" to 312L, "no_room" to true),
            textOf(Untold(gap, hadNoRoom = true)),
        )
    }

    @Test
    fun `a warning without a number says why`() {
        val noRoom = mapOf<String, Any?>("no_room" to true)
        val broken = "dropped entries this sink did not take, and cannot say how many, " +
            "as the stack or the memory was full"

        assertEquals(
            "may have lost entries, as the stack or the memory was full" to noRoom,
            textOf(Untold(counted = null, hadNoRoom = true)),
        )
        assertEquals(broken to noRoom, textOf(Untold(counted = null, isCountBroken = true)))
        assertEquals(broken to noRoom, textOf(Untold(gap, hadNoRoom = true, isCountBroken = true)))
    }

    @Test
    fun `the end of a removed sink says what it lost in all`() {
        fun says(count: Long?, hadNoRoom: Boolean) =
            lossAtEnd(Phase.Dead.Closed(Ok(Unit)), count, hadNoRoom, sends = false)

        assertNull(says(0, hadNoRoom = false))
        assertEquals("was removed and closed: 3 entries lost in all", says(3, hadNoRoom = false)?.says)
        assertEquals(
            "was removed and closed: 3 entries lost in all, and maybe more, as the stack or the memory was full",
            says(3, hadNoRoom = true)?.says,
        )
        assertEquals(LoggerReport.Loss.Removed(null, hadNoRoom = true), says(null, hadNoRoom = true)?.loss)
    }

    // A count that breaks off

    private class RanOut : Error("ran out")

    /** Entries of which there is no room to count one. */
    private class Uncounted(private val entries: List<LogEntry>) : AbstractList<LogEntry>() {
        override val size: Int
            get() = entries.size

        override fun get(index: Int): LogEntry = throw RanOut()
    }

    private val queue = EntryQueue(capacity = 2, DropPolicy.Newest)

    private fun booksWith(
        noRoom: NoRoomMarks = NoRoomMarks(IntArray(Severity.OFF + 1), IntArray(1), Severity.VERBOSE),
    ) = SinkBooks(
        queue,
        onFailure = SinkFailure.Drop(Duration.ZERO),
        batch = 1,
        tellsGivenUp = false,
        sends = false,
        gather = Duration.ZERO,
        HostRecorder(),
        noRoom,
    )

    private fun SinkBooks.assertUnknown() {
        assertEquals(SinkHealth(null, 0, hadNoRoom = true), healthNow.copy(failures = 0, failingSince = null))
        assertNull(healthNow.dropped)
    }

    // The log call that ends a config removes its sinks first, and says only then that it had no room.
    @Test
    fun `a log call without room is noted by a sink that was removed and is not done`() {
        val marks = IntArray(Severity.OFF + 1)
        val books = booksWith(NoRoomMarks(marks, IntArray(1), Severity.VERBOSE))
        val _ = queue.offer(testEntry("1"))
        books.remove(TimeSource.Monotonic.markNow() + 1.minutes)

        raise(marks, Severity.INFO)

        assertTrue(books.healthNow.hadNoRoom)
    }

    @Test
    fun `a transform whose losses cannot be counted leaves no number`() {
        val books = booksWith()
        val _ = queue.offer(testEntry("1"))
        val call = assertIs<Todo.Write>(books.tell(Action.Ask)).call
        val lost = Uncounted(call.batch.entries)

        repeat(2) {
            val _ = assertFailsWith<RanOut> { books.transformed(call, emptyList(), lost) }
            books.assertUnknown()
        }
        assertTrue(books.transformed(call, emptyList(), listOf(testEntry("1"))))

        books.assertUnknown()
    }

    @Test
    fun `a failed batch that cannot be counted leaves no number`() {
        val books = booksWith()
        val _ = queue.offer(testEntry("1"))
        val call = assertIs<Todo.Write>(books.tell(Action.Ask)).call
        assertTrue(books.transformed(call, Uncounted(call.batch.entries), lost = emptyList()))

        repeat(2) {
            val _ = assertFailsWith<RanOut> { books.tell(Action.Returned(call, refusedCall, spread = 0.0)) }
            books.assertUnknown()
        }
    }

    @Test
    fun `a broken count is told of once`() {
        val books = booksWith()
        val _ = queue.offer(testEntry("1"))
        val call = assertIs<Todo.Write>(books.tell(Action.Ask)).call
        val _ = assertFailsWith<RanOut> { books.transformed(call, emptyList(), Uncounted(call.batch.entries)) }

        val told = books.toTell(call)!!
        assertTrue(told.isCountBroken)
        books.told(told)
        assertNull(books.toTell(call))
    }
}
