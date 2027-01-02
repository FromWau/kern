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
    fun `a change of a level misses no log call without room around it`() {
        val sink = Recorder()
        val installed = logger.addOrFail(sink, SinkConfig(LogLevel.INFO))
        fun take(level: LogLevel) =
            logger.configureHere { it.copy(sinks = listOf(ConfiguredSink(sink, SinkConfig(level)))) }.assertSuccess()
        take(LogLevel.ERROR)

        // At a level it does not take, or takes in a moment: the change is in force before the sink hears of it.
        note(LogLevel.DEBUG)
        assertEquals(SinkHealth(), installed.health.value)
        take(LogLevel.DEBUG)
        assertTrue(installed.hadNoRoom)

        val other = logger.addOrFail(Recorder("other"), SinkConfig(LogLevel.DEBUG))
        note(LogLevel.INFO)
        logger.configureHere { config ->
            config.copy(sinks = config.sinks.map { it.copy(config = SinkConfig(LogLevel.ERROR)) })
        }.assertSuccess()
        assertTrue(other.hadNoRoom)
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

    @Test
    fun `a warning says how many were dropped or why it cannot and whether there may be more`() {
        val dropped = "dropped 312 entries this sink did not take, logged ${gap.span()}"
        val full = "as the stack or the memory was full"
        val broken = "dropped entries this sink did not take, and cannot say how many, $full"
        val count = "dropped" to 312L
        val noRoom = "no_room" to true
        val expected = mapOf(
            Untold(gap) to (dropped to mapOf(count)),
            Untold(gap, hadNoRoom = true) to ("$dropped, and may have lost more, $full" to mapOf(count, noRoom)),
            Untold(counted = null, hadNoRoom = true) to ("may have lost entries, $full" to mapOf(noRoom)),
            Untold(gap, isCountBroken = true) to (broken to mapOf(noRoom)),
        )

        val made = expected.mapValues { (val untold = key) -> gapEntry(untold).let { it.message to it.fields } }
        assertEquals(expected, made)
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

    /** The call that writes the one entry, "1", that is queued for it. */
    private fun SinkBooks.beginWrite(): Call.Write {
        val _ = queue.offer(testEntry("1"))
        return assertIs<Todo.Write>(tell(Action.Ask)).call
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
    fun `a transform whose losses cannot be counted leaves no number for good and is told of once`() {
        val books = booksWith()
        val call = books.beginWrite()

        val _ = assertFailsWith<RanOut> { books.transformed(call, emptyList(), Uncounted(call.batch.entries)) }

        val told = books.toTell(call)!!
        assertTrue(told.isCountBroken)
        books.told(told)
        assertNull(books.toTell(call))
        assertTrue(books.transformed(call, emptyList(), listOf(testEntry("1"))))
        assertEquals(SinkHealth(droppedBy = null, hadNoRoom = true), books.healthNow)
    }

    @Test
    fun `a failed batch that cannot be counted leaves no number`() {
        val books = booksWith()
        val call = books.beginWrite()
        assertTrue(books.transformed(call, Uncounted(call.batch.entries), lost = emptyList()))

        val _ = assertFailsWith<RanOut> { books.tell(Action.Returned(call, Err(refused), spread = 0.0)) }

        assertNull(books.healthNow.dropped)
    }

    @Test
    fun `whoever collects the health hears of a count that broke in the queue`() {
        val books = booksWith()
        val health = books.health
        val _ = queue.offer(testEntry("1"))
        val _ = assertFailsWith<RanOut> { queue.drain { throw RanOut() } }

        val _ = books.tell(Action.Ask)

        assertEquals(SinkHealth(droppedBy = null, hadNoRoom = true), health.value)
    }
}
