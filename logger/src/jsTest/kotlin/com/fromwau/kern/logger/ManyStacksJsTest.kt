package com.fromwau.kern.logger

import com.fromwau.kern.result.errorOrNull
import kotlin.js.js
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest

/** The engine's settings for the traces of errors. As the test runner has them, those of full stacks take seconds. */
internal class StackTraces {
    // The one of the test runner reads the source maps anew at each trace.
    private val prepare: dynamic = js("Error").prepareStackTrace
    private val limit: dynamic = js("Error").stackTraceLimit

    /**
     * Whether the engine hands `prepareStackTrace` the frames of a trace and tells where the function of each begins,
     * as V8 does. Changes the settings, for [reset] to put back.
     */
    fun tellsFrames(): Boolean {
        js("Error").prepareStackTrace = { _: dynamic, frames: dynamic -> frames }
        val frames = js("new Error().stack")
        return js("Array.isArray(frames)") && js("typeof frames[0].getEnclosingLineNumber === 'function'")
    }

    fun limitTo(frames: Int) {
        js("Error").prepareStackTrace = undefined
        js("Error").stackTraceLimit = frames
    }

    fun reset() {
        js("Error").prepareStackTrace = prepare
        js("Error").stackTraceLimit = limit
    }
}

/**
 * Calls from the innermost frames of many full stacks, each filled a few bytes further than the last, so that they run
 * out of room at as many places as can be. JS alone, as [NoRoomJsTest].
 */
class ManyStacksJsTest {
    private val logger = testLogger()
    private val log = logger.tag("app")
    private var framesLeft = 0
    private var tries = 0

    // Those the engine refused before their first step, which the caller gets.
    private val hasThrown = BooleanArray(MOST_CALLS)
    private var call: () -> Unit = {}

    // Set by a call as what it is about returned, as the return of its own block may find no room.
    private var isDone = false
    private var logged = 0

    private val traces = StackTraces()

    @BeforeTest
    fun setUp() = traces.limitTo(frames = 0)

    @AfterTest
    fun cleanup() {
        traces.reset()
        logger.removeAll()
    }

    /** Runs [test] and waits for its sinks to end, which would otherwise hold up whichever test comes next. */
    private fun thenEndSinks(test: suspend () -> Unit) = runTest {
        test()
        val installed = logger.sinks.value
        logger.removeAll()
        installed.forEach { sink -> val _ = sink.state.first { it is SinkState.Done } }
    }

    private object FullStack : Throwable() {
        private fun readResolve(): Any = FullStack
    }

    private fun fillThenCall(): Int = try {
        fillThenCall() + 1
    } catch (_: dynamic) {
        if (framesLeft > 0) {
            framesLeft -= 1
            val place = tries
            tries = place + 1
            try {
                isDone = false
                call()
            } catch (_: dynamic) {
                if (!isDone) hasThrown[place] = true
            }
            throw FullStack
        }
        0
    }

    /** Has a frame of its own size, so each more of them ends the stack at another place. */
    private fun fillBehind(frames: Int): Int = if (frames == 0) fillThenCall() else fillBehind(frames - 1) + 1

    /** Makes [call] from the innermost [frames] of the full [stacks], with [between] after each, with room again. */
    private fun callOnFullStacks(
        frames: Int,
        stacks: IntRange = 0..<STACKS,
        between: () -> Unit = {},
        call: () -> Unit,
    ) {
        this.call = call
        val _ = FullStack
        repeat(WARM) { call() }
        stacks.forEach { stack ->
            framesLeft = frames
            val _ = fillBehind(stack)
            between()
        }
        assertEquals(stacks.count() * frames, tries)
    }

    /** That each sink of [count] wrote or lost each entry, but for those whose call threw at the caller. */
    private suspend fun assertWrittenOrCounted(
        count: Int,
        capacity: Int = 10_000,
        stacks: IntRange = 0..<STACKS,
    ) {
        val sinks = List(count) { Recorder("$it", capacity = capacity) }
        val installed = sinks.map { logger.addOrFail(it) }
        val message = { "${tries - 1}" }
        callOnFullStacks(LOG_FRAMES, stacks) {
            log.i(message = message)
            isDone = true
        }
        val _ = logger.awaitFlushed()

        val began = WARM + tries - hasThrown.count { it }
        val wrong = sinks.zip(installed).mapNotNull { (val sink = first, val handle = second) ->
            val written = sink.messages.count { !it.startsWith("dropped") }
            val lost = handle.health.value.dropped
            "${sink.name}: $written written, $lost lost of $began".takeIf { written + lost != began.toLong() }
        }
        assertEquals(emptyList(), wrong)
        val counted = installed.sumOf { it.health.value.dropped }
        assertTrue(counted > 0, "nothing had no room")
    }

    // In thirds, as each test has Mocha's 2 seconds, which all stacks at once took on a busy runner.

    @Test
    fun `every log call to 2 sinks is written or counted once for each on the first third of stacks`() =
        thenEndSinks { assertWrittenOrCounted(count = 2, stacks = FIRST_THIRD) }

    @Test
    fun `every log call to 2 sinks is written or counted once for each on the second third of stacks`() =
        thenEndSinks { assertWrittenOrCounted(count = 2, stacks = SECOND_THIRD) }

    @Test
    fun `every log call to 2 sinks is written or counted once for each on the last third of stacks`() =
        thenEndSinks { assertWrittenOrCounted(count = 2, stacks = LAST_THIRD) }

    @Test
    fun `every log call to 9 sinks is written or counted once for each on the first third of stacks`() =
        thenEndSinks { assertWrittenOrCounted(count = 9, stacks = FIRST_THIRD) }

    @Test
    fun `every log call to 9 sinks is written or counted once for each on the second third of stacks`() =
        thenEndSinks { assertWrittenOrCounted(count = 9, stacks = SECOND_THIRD) }

    @Test
    fun `every log call to 9 sinks is written or counted once for each on the last third of stacks`() =
        thenEndSinks { assertWrittenOrCounted(count = 9, stacks = LAST_THIRD) }

    // In sixths, for the same reason.

    @Test
    fun `every log call to 17 sinks is written or counted once for each on stacks 0 to 24`() =
        thenEndSinks { assertWrittenOrCounted(count = 17, stacks = 0..24) }

    @Test
    fun `every log call to 17 sinks is written or counted once for each on stacks 25 to 49`() =
        thenEndSinks { assertWrittenOrCounted(count = 17, stacks = 25..49) }

    @Test
    fun `every log call to 17 sinks is written or counted once for each on stacks 50 to 74`() =
        thenEndSinks { assertWrittenOrCounted(count = 17, stacks = 50..74) }

    @Test
    fun `every log call to 17 sinks is written or counted once for each on stacks 75 to 99`() =
        thenEndSinks { assertWrittenOrCounted(count = 17, stacks = 75..99) }

    @Test
    fun `every log call to 17 sinks is written or counted once for each on stacks 100 to 124`() =
        thenEndSinks { assertWrittenOrCounted(count = 17, stacks = 100..124) }

    @Test
    fun `every log call to 17 sinks is written or counted once for each on stacks 125 to 149`() =
        thenEndSinks { assertWrittenOrCounted(count = 17, stacks = 125..149) }

    @Test
    fun `every log call to a full queue is written or counted once`() =
        thenEndSinks { assertWrittenOrCounted(count = 2, capacity = 2) }

    // In tenths, as what these calls leave to do takes Firefox and WebKit far longer than the calls.

    @Test
    fun `no flush or close on a full stack has one with room refused after it on stacks 0 to 14`() =
        thenEndSinks { assertNoneRefusedAfter(0..14) }

    @Test
    fun `no flush or close on a full stack has one with room refused after it on stacks 15 to 29`() =
        thenEndSinks { assertNoneRefusedAfter(15..29) }

    @Test
    fun `no flush or close on a full stack has one with room refused after it on stacks 30 to 44`() =
        thenEndSinks { assertNoneRefusedAfter(30..44) }

    @Test
    fun `no flush or close on a full stack has one with room refused after it on stacks 45 to 59`() =
        thenEndSinks { assertNoneRefusedAfter(45..59) }

    @Test
    fun `no flush or close on a full stack has one with room refused after it on stacks 60 to 74`() =
        thenEndSinks { assertNoneRefusedAfter(60..74) }

    @Test
    fun `no flush or close on a full stack has one with room refused after it on stacks 75 to 89`() =
        thenEndSinks { assertNoneRefusedAfter(75..89) }

    @Test
    fun `no flush or close on a full stack has one with room refused after it on stacks 90 to 104`() =
        thenEndSinks { assertNoneRefusedAfter(90..104) }

    @Test
    fun `no flush or close on a full stack has one with room refused after it on stacks 105 to 119`() =
        thenEndSinks { assertNoneRefusedAfter(105..119) }

    @Test
    fun `no flush or close on a full stack has one with room refused after it on stacks 120 to 134`() =
        thenEndSinks { assertNoneRefusedAfter(120..134) }

    @Test
    fun `no flush or close on a full stack has one with room refused after it on stacks 135 to 149`() =
        thenEndSinks { assertNoneRefusedAfter(135..149) }

    /** That a flush with room is not refused after flushes and closes on each of the full [stacks]. */
    private fun assertNoneRefusedAfter(stacks: IntRange) {
        val sink = Recorder("app")
        val installed = logger.addOrFail(sink)
        val calls = listOf({ val _ = logger.flush() }, { val _ = logger.close() }, { val _ = installed.close() })
        val message = { "entry" }
        val refused = mutableListOf<Any?>()

        callOnFullStacks(
            FLUSH_FRAMES,
            stacks,
            between = {
                val flushed = logger.flush().errorOrNull()
                if (flushed != null && flushed !is FlushError.Lost) refused += flushed
            },
        ) {
            log.i(message = message)
            logged += 1
            calls[framesLeft % calls.size]()
        }

        assertEquals(emptyList(), refused)
        assertEquals(0, installed.queued)
        assertEquals(logged.toLong(), sink.messages.count { it == "entry" } + installed.health.value.dropped)
    }

    @Test
    fun `an entry whose offer to a queue throws is not in the queue`() {
        val at = Instant.fromEpochSeconds(1)
        val queues = Array(STACKS * QUEUE_FRAMES + WARM) { EntryQueue(capacity = 4, DropPolicy.Newest) }
        val entry = LogEntry(at, "app", LogLevel.INFO, "entry")
        val hasReturned = BooleanArray(queues.size)
        var place = 0
        callOnFullStacks(QUEUE_FRAMES) {
            val queue = queues[place]
            place += 1
            val _ = queue.offer(entry)
            hasReturned[place - 1] = true
        }

        val wrong = (0..<place).filter { (queues[it].take(limit = 4) != null) != hasReturned[it] }
        assertEquals(emptyList(), wrong)
        assertTrue(hasReturned.count { !it } > 0, "each had room")
    }

    private companion object {
        const val WARM = 3
        const val STACKS = 150
        val FIRST_THIRD = 0..<50
        val SECOND_THIRD = 50..<100
        val LAST_THIRD = 100..<STACKS

        // From where all of a call has room.
        const val QUEUE_FRAMES = 12
        const val LOG_FRAMES = 40
        const val FLUSH_FRAMES = 60
        const val MOST_CALLS = STACKS * FLUSH_FRAMES
    }
}
