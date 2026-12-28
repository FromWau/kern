package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/** Calls to the logger on a full stack. JS alone, as Kotlin on Wasm cannot catch the engine's error for one. */
class NoRoomJsTest {
    /** A logger for one call, with two sinks, so that a call can run out of room between them. */
    private class Target(isHeld: Boolean = false, private val entries: Int = 0) {
        val logger = testLogger()
        val sinks = listOf(Recorder("first", capacity = MOST_ENTRIES), Recorder("second", capacity = MOST_ENTRIES))
        val installed = sinks.map { logger.addOrFail(it) }
        val log = logger.tag("app")

        init {
            if (isHeld) logger.holdUntilConfigured()
            repeat(entries) { log.i { "entry $it" } }
        }

        /** What each sink wrote and lost, where that is not every entry once. */
        fun wrong(): List<String> = sinks.zip(installed) { sink, handle ->
            val written = sink.messages.filter { it.startsWith("entry") }
            val lost = handle.health.value.dropped
            "${sink.name}: $written written, $lost lost, ${handle.queued} queued, ${handle.state.value}".takeIf {
                written.toSet().size != written.size || written.size + lost != entries.toLong() || handle.queued != 0
            }
        }.filterNotNull()
    }

    // Plain fields and arrays, as noting a call must need no room either.
    private var calling = LOG
    private var targets = emptyArray<Target>()
    private var logger = testLogger()
    private var installed = testLogger().addOrFail(Recorder())
    private var log = logger.tag("app")
    private var framesLeft = 0
    private var tries = 0

    /** What each flush and close returned. */
    private val answers = arrayOfNulls<Any>(MOST_CALLS)

    /** What each call threw. */
    private val throws = arrayOfNulls<Throwable>(MOST_CALLS)

    private val message = { "${tries - 1}" }

    // The one of the test runner reads the source maps anew at each trace on a full stack, for seconds in all.
    private val prepareStackTrace: dynamic = js("Error").prepareStackTrace

    @AfterTest
    fun cleanup() {
        js("Error").prepareStackTrace = prepareStackTrace
        (targets.map { it.logger } + logger).forEach { it.removeAll() }
    }

    /** Fills the stack, then makes a call in each of the innermost calls on the way back. */
    private fun fillThenCall(): Int = try {
        fillThenCall() + 1
    } catch (_: Throwable) {
        if (framesLeft > 0) {
            framesLeft -= 1
            val before = tries
            try {
                callHere()
            } catch (e: dynamic) {
                // Of anything, as the check for a Throwable is a call, which would lose what was thrown here.
                if (tries > before) throws[tries - 1] = e
            }
            throw FullStack
        }
        0
    }

    private fun callHere() {
        if (calling != LOG) {
            logger = targets[tries].logger
            installed = targets[tries].installed[0]
        }
        // The call is the next step, so whatever is thrown from here on comes from it.
        tries += 1
        when (calling) {
            LOG -> log.i(message = message)
            FLUSH -> answers[tries - 1] = logger.flush()
            CLOSE -> answers[tries - 1] = logger.close()
            CLOSE_SINK -> answers[tries - 1] = installed.close()
        }
    }

    /** [fillThenCall] with frames that begin elsewhere for each [step], so the calls run out of room elsewhere too. */
    private fun fillFrom(step: Int): Int = if (step == 0) fillThenCall() else fillFrom(step - 1) + 1

    // Made beforehand, as a full stack has no room for it.
    private object FullStack : Throwable() {
        private fun readResolve(): Any = FullStack
    }

    private val thrown: Int
        get() = throws.count { it != null }

    /**
     * Where a call threw from the inside, or null. The engine throws before the first step of a function that has no
     * room for its own frame, which nothing in that can catch: the function is then the innermost of the trace, right
     * above the caller.
     */
    private fun leak(): String? = throws.filterNotNull().map { it.stackTraceToString().lines().take(4) }
        .firstOrNull { "callHere" !in it[2] }?.joinToString(" ")

    private fun callOnFullStack(calling: Int, rounds: Int) {
        this.calling = calling
        val _ = FullStack
        js("Error").prepareStackTrace = undefined
        // V8 compiles a function at its first call, for which so full a stack has no room.
        repeat(WARM) { callHere() }
        repeat(rounds) { round ->
            framesLeft = FRAMES
            val _ = fillFrom(round)
        }
        assertTrue(tries > rounds * FRAMES / 2, "only $tries calls were made")
    }

    @Test
    fun `every log call on a full stack is written or counted and told of`() = runTest {
        val target = Target()
        logger = target.logger
        log = target.log
        callOnFullStack(LOG, LOG_ROUNDS)
        val counted = target.installed.map { it.health.value.dropped }
        log.i { "after" }

        val flushed = assertIs<FlushError.Lost>(logger.awaitFlushed().errorOrNull()).lost
        val began = tries - thrown
        target.sinks.zip(target.installed).forEachIndexed { index, (sink, handle) ->
            val written = sink.messages.filter { it != "after" && !it.startsWith("dropped") }
            assertEquals(written.toSet().size, written.size, "written twice")
            assertEquals(began.toLong(), written.size + counted[index], "written or counted, of $tries")
            assertEquals(mapOf(DropCause.NO_ROOM to counted[index]), handle.health.value.droppedBy)
            assertEquals(counted[index], flushed[sink.name]?.count)
            assertEquals(counted[index], sink.entries.sumOf { it.warnsOf ?: 0 })
            assertEquals("after", sink.messages.last())
        }
        assertOnlyThrewBeforeItBegan(most = MOST_REFUSED * LOG_ROUNDS)
    }

    @Test
    fun `an entry pending as a flush meets a full stack is written once`() = runTest {
        assertCountsOnce(FLUSH) { Target(entries = 1) }
    }

    @Test
    fun `an entry pending as a close meets a full stack is written once`() = runTest {
        assertCountsOnce(CLOSE) { Target(entries = 1) }
    }

    @Test
    fun `an entry pending as a close of its sink meets a full stack is written once`() = runTest {
        assertCountsOnce(CLOSE_SINK) { Target(entries = 1) }
    }

    @Test
    fun `an entry of a hold counts once however little stack the flush that ends it found`() = runTest {
        assertCountsOnce(FLUSH) { Target(isHeld = true, entries = 3) }
    }

    @Test
    fun `an entry of a hold counts once however little stack the close that ends it found`() = runTest {
        assertCountsOnce(CLOSE) { Target(isHeld = true, entries = 3) }
    }

    @Test
    fun `an entry pending as a flush meets a full stack is not lost by a removal`() = runTest {
        targets = Array(FRAMES + WARM) { Target(entries = 1) }
        callOnFullStack(FLUSH, rounds = 1)

        targets.forEach { it.logger.removeAll() }
        eventually { targets.all { target -> target.installed.all { it.state.value is SinkState.Done } } }

        assertEquals(emptyList(), targets.flatMap { it.wrong() })
    }

    private fun assertOnlyThrewBeforeItBegan(most: Int) {
        assertEquals(null, leak())
        assertTrue(thrown <= most, "$thrown of $tries threw")
    }

    /** That each call returns a typed answer and a later flush finds every entry of its logger written or counted. */
    private suspend fun assertCountsOnce(calling: Int, target: () -> Target) {
        targets = Array(FRAMES + WARM) { target() }
        callOnFullStack(calling, rounds = 1)

        val answered = answers.take(tries).filterNotNull()
        val refused = answered.count { it == Err(FlushError.NoRoom) || it == Err(CloseError.NoRoom) }
        assertTrue(refused > 0, "none was refused")
        assertOnlyThrewBeforeItBegan(most = 0)

        targets.forEach { val _ = it.logger.awaitFlushed() }
        assertEquals(emptyList(), targets.flatMap { it.wrong() })
    }

    private companion object {
        // What to call on a full stack. Numbers, as reading the entry of an enum is a call.
        const val LOG = 0
        const val FLUSH = 1
        const val CLOSE = 2
        const val CLOSE_SINK = 3

        const val FRAMES = 40
        const val LOG_ROUNDS = 2

        // How many log calls of one full stack the engine may refuse before their first step. Three at most were seen.
        const val MOST_REFUSED = 4
        const val WARM = 3
        const val MOST_CALLS = FRAMES * LOG_ROUNDS + WARM
        const val MOST_ENTRIES = 10_000
    }
}
