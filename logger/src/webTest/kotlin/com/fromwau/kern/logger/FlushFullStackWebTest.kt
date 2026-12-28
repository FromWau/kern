package com.fromwau.kern.logger

import com.fromwau.kern.test.support.becomesTrue
import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

class FlushFullStackWebTest {
    private val logger = testLogger()

    @AfterTest
    fun cleanup() = logger.removeAll()

    /** Runs [call] where there is no longer room for [levels] of the logger's own check. */
    private fun withLess(levels: Int, call: () -> Unit): Int {
        val hasMore = try {
            requireStackRoom(levels)
            true
        } catch (_: Throwable) {
            false
        }
        if (hasMore) return withLess(levels, call) + 1
        call()
        return 0
    }

    @Test
    fun `the worker writes the queue after a flush found too little stack`() = runTest {
        val sink = Recorder()
        val _ = logger.addOrFail(sink)
        val flush = { val _ = logger.flush(1.seconds) }
        logger.tag("app").i { "first" }
        // V8 compiles a function at its first call, for which so full a stack may have no room.
        try {
            val _ = withLess(300, flush)
        } catch (_: Throwable) {
        }
        flush()

        listOf(150, 200, 220, 240, 300).forEachIndexed { round, room ->
            logger.tag("app").i { "queued" }
            val _ = withLess(room, flush)
            // Without another call to the logger, which would put a new worker in place.
            eventually { sink.messages.size == round + 2 }
        }

        assertEquals(6, sink.messages.size)
    }

    private class Closed(val logger: Logger, val sink: Recorder)

    /** Waits in real time, as the clock of runTest does not. */
    private suspend fun waitFor(time: Duration) = withContext(Dispatchers.Default) { delay(time) }

    /** A logger whose one sink has an entry queued and sleeps for minutes, once closed with less than [room]. */
    private suspend fun closedWithLess(room: Int, timeout: Duration): Closed {
        val paused = testLogger()
        val sink = Recorder(
            onFailure = SinkFailure.Retry(10.minutes),
            failWith = { attempt, _ -> refused.takeIf { attempt == 1 } },
        )
        val installed = paused.addOrFail(sink)
        paused.tag("app").i { "queued" }
        eventually { sink.attempts == 1 && installed.isAsleep }
        // It counts as asleep a moment before its pause begins, and looks once more whether it was woken.
        waitFor(20.milliseconds)
        val _ = withLess(room) {
            // Caught here, as V8 may have no room to compile what the first such close calls.
            try {
                val _ = paused.close(timeout)
            } catch (_: Throwable) {
            }
        }
        return Closed(paused, sink)
    }

    // Filling the stack takes a slow machine up to half a second each time, so every test here does it three times
    // at most and fits Mocha's two seconds.
    @Test
    fun `a close that found far too little stack changes nothing`() = runTest {
        assertNothingChangesWithLess(150, 210)
    }

    @Test
    fun `a close that found too little stack changes nothing`() = runTest {
        assertNothingChangesWithLess(230, 250)
    }

    @Test
    fun `a close that found a little too little stack changes nothing`() = runTest {
        assertNothingChangesWithLess(270, 290)
    }

    private suspend fun assertNothingChangesWithLess(vararg rooms: Int) {
        closedWithLess(400, 1.milliseconds).logger.removeAll()

        val closed = rooms.map { closedWithLess(it, 100.milliseconds) }
        waitFor(200.milliseconds)

        val sinks = closed.map { it.logger.sinks.value.single() }
        val left = sinks.map { it.queued to it.health.value.dropped }
        val closes = closed.map { it.sink.closes }
        closed.forEach { it.logger.removeAll() }
        assertEquals(List(closed.size) { 1 to 0L }, left)
        assertEquals(List(closed.size) { 0 }, closes)
    }

    // How much stack is enough depends on what the engine has compiled by then: Firefox found 330 too little once the
    // tests before this one had run. So at the border either whole outcome is right, and none in between.
    @Test
    fun `a close with hardly more stack than it needs writes the queue or changes nothing`() = runTest {
        closedWithLess(400, 1.milliseconds).logger.removeAll()

        listOf(330, 360).forEach { room ->
            val closed = closedWithLess(room, 30.seconds)
            val isWritten = becomesTrue(300.milliseconds, every = 5.milliseconds) {
                closed.sink.messages == listOf("queued") && closed.sink.closes == 1
            }
            val sink = closed.logger.sinks.value.single()
            val left = Triple(closed.sink.messages, closed.sink.closes, sink.queued to sink.health.value.dropped)
            closed.logger.removeAll()
            if (!isWritten) assertEquals(Triple(emptyList(), 0, 1 to 0L), left, "room $room")
        }
    }

    @Test
    fun `a close with some more stack than it needs has the queue written`() = runTest {
        closedWithLess(400, 1.milliseconds).logger.removeAll()

        listOf(400, 480).forEach { room ->
            val closed = closedWithLess(room, 30.seconds)
            eventually { closed.sink.messages == listOf("queued") && closed.sink.closes == 1 }
            closed.logger.removeAll()
        }
    }

    @Test
    fun `an entry held counts once when a flush found hardly any stack`() = runTest {
        assertHeldCountsOnceWithLess(400, 100, 150)
    }

    @Test
    fun `an entry held counts once when a flush found too little stack`() = runTest {
        assertHeldCountsOnceWithLess(200, 250, 290)
    }

    @Test
    fun `an entry held counts once when a flush found nearly enough stack`() = runTest {
        assertHeldCountsOnceWithLess(310, 350)
    }

    private suspend fun assertHeldCountsOnceWithLess(vararg rooms: Int) {
        rooms.forEach { room ->
            val held = testLogger()
            val sink = Recorder()
            val installed = held.addOrFail(sink)
            held.holdUntilConfigured()
            held.tag("app").i { "held" }
            val _ = withLess(room) {
                try {
                    val _ = held.flush(1.seconds)
                } catch (_: Throwable) {
                }
            }
            val _ = held.awaitFlushed()
            assertEquals(listOf("held") to 0L, sink.messages to installed.health.value.dropped, "room $room")
            held.removeAll()
        }
    }
}
