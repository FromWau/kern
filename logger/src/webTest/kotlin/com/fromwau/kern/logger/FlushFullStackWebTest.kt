package com.fromwau.kern.logger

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

    /** Waits in real time, as the clock of runTest does not. */
    private suspend fun waitFor(time: Duration) = withContext(Dispatchers.Default) { delay(time) }

    /** A logger whose one sink has an entry queued and sleeps for minutes, once closed with less than [room]. */
    private suspend fun closedWithLess(room: Int): Logger {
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
                val _ = paused.close(500.milliseconds)
            } catch (_: Throwable) {
            }
        }
        return paused
    }

    @Test
    fun `a close that found too little stack drops nothing its worker had time to write`() = runTest {
        closedWithLess(300).removeAll()

        val loggers = listOf(210, 220, 230, 240, 250, 260).map { closedWithLess(it) }
        waitFor(700.milliseconds)

        val dropped = loggers.map { it.sinks.value.single().health.value.dropped }
        loggers.forEach { it.removeAll() }
        assertEquals(List(loggers.size) { 0L }, dropped)
    }
}
