package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/** Calls to the logger from each frame of a full stack with an even number. */
class NoRoomEvenJsTest : NoRoomJsTest(remainder = 0)

/** Those from the frames in between, apart so that each test stays far from Mocha's 2 seconds. */
class NoRoomOddJsTest : NoRoomJsTest(remainder = 1)

/**
 * Calls to the logger on a full stack. JS alone, as Kotlin on Wasm cannot catch the engine's error for one.
 *
 * @param remainder of a frame's number divided by two, for the frames that make a call.
 */
abstract class NoRoomJsTest(private val remainder: Int) {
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

        val hasEnded: Boolean
            get() = installed.all { it.state.value is SinkState.Done }

        val hasNoSinksInForce: Boolean
            get() = logger.inForce.sinks.isEmpty()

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
    private var loggers = emptyArray<Logger>()
    private var handles = emptyArray<InstalledSink>()
    private val logger = testLogger()
    private val log = logger.tag("app")
    private var framesLeft = 0
    private var tries = 0

    /** What each flush, close and configure returned. */
    private val answers = arrayOfNulls<Any>(MOST_CALLS)

    /** What each call threw. */
    private val throws = arrayOfNulls<Throwable>(MOST_CALLS)

    private val message = { "${tries - 1}" }
    private val failure: Result<Unit, FlushError> = Err(FlushError.NoRoom)
    private val level = LogLevel.ERROR
    private val pick: (FlushError) -> LogLevel = { level }
    private val noSinks = LoggerConfig(emptyList())
    private val removeAll: (LoggerConfig) -> LoggerConfig = { noSinks }

    // The one of the test runner reads the source maps anew at each trace on a full stack, for seconds in all.
    private val prepareStackTrace: dynamic = js("Error").prepareStackTrace

    @AfterTest
    fun cleanup() {
        js("Error").prepareStackTrace = prepareStackTrace
        (targets.map { it.logger } + logger).forEach { it.removeAll() }
    }

    /** Fills the stack, then makes a call in every other one of the innermost frames on the way back. */
    private fun fillThenCall(): Int = try {
        fillThenCall() + 1
    } catch (_: Throwable) {
        if (framesLeft > 0) {
            framesLeft -= 1
            val before = tries
            try {
                if (framesLeft % 2 == remainder) callHere()
            } catch (e: dynamic) {
                // Of anything, as the check for a Throwable is a call, which would lose what was thrown here.
                if (tries > before) throws[tries - 1] = e
            }
            throw FullStack
        }
        0
    }

    private fun callHere() {
        // Each call is one step on what was looked up before, so whatever is thrown from here on comes from it.
        tries += 1
        when (calling) {
            LOG -> log.i(message = message)
            LOG_ERROR -> failure.logError(log, message = message)
            LOG_ERROR_AT -> failure.logError(log, level = level, message = message)
            LOG_ERROR_PICKED -> failure.logError(log, level = pick, message = message)
            LOGGER_LOG -> logger.log("app", level, message = message)
            FLUSH -> answers[tries - 1] = loggers[tries - 1].flush()
            CLOSE -> answers[tries - 1] = loggers[tries - 1].close()
            CLOSE_SINK -> answers[tries - 1] = handles[tries - 1].close()
            CONFIGURE -> answers[tries - 1] = loggers[tries - 1].configure(removeAll)
        }
    }

    // Made beforehand, as a full stack has no room for it.
    private object FullStack : Throwable() {
        private fun readResolve(): Any = FullStack
    }

    private val thrown: Int
        get() = throws.count { it != null }

    /**
     * Where a call threw from the inside, or null. The engine throws before the first step of a function that has no
     * room for its own frame, which nothing in that can catch: the function called is then the innermost of the trace,
     * right above the caller, and in the first line of it. A throw further down came from its `catch`.
     */
    private fun leak(): String? {
        js("Error").prepareStackTrace = { _: dynamic, frames: dynamic ->
            val steps = frames[0].getLineNumber() - frames[0].getEnclosingLineNumber()
            "${frames[0].getFunctionName()} +$steps < ${frames[1].getFunctionName()}"
        }
        return throws.filterNotNull().map { it.asDynamic().stack as String }.firstOrNull { trace ->
            val lines = trace.substringAfter("+").substringBefore(" ").toInt()
            "callHere" !in trace.substringAfter("<") || lines > 1
        }
    }

    private fun callOnFullStack(calling: Int) {
        this.calling = calling
        val _ = FullStack
        js("Error").prepareStackTrace = undefined
        // V8 compiles a function at its first call, for which so full a stack has no room.
        repeat(WARM) { callHere() }
        framesLeft = FRAMES
        val _ = fillThenCall()
        assertTrue(tries > FRAMES / 4, "only $tries calls were made")
        assertEquals(null, leak(), "threw from inside the logger")
        assertTrue(thrown <= MOST_REFUSED, "$thrown of $tries threw")
    }

    private fun makeTargets(target: () -> Target) {
        targets = Array(FRAMES / 2 + WARM) { target() }
        loggers = Array(targets.size) { targets[it].logger }
        handles = Array(targets.size) { targets[it].installed[0] }
    }

    /** That each entry one kind of log call logs is written or counted, and told of. */
    private suspend fun assertWrittenOrCounted(calling: Int) {
        val sinks = listOf(Recorder("first", capacity = MOST_ENTRIES), Recorder("second", capacity = MOST_ENTRIES))
        val installed = sinks.map { logger.addOrFail(it) }
        callOnFullStack(calling)
        val counted = installed.map { it.health.value.dropped }
        log.i { "after" }

        val flushed = assertIs<FlushError.Lost>(logger.awaitFlushed().errorOrNull()).lost
        val began = tries - thrown
        sinks.zip(installed).forEachIndexed { index, (sink, handle) ->
            val written = sink.messages.filter { it != "after" && !it.startsWith("dropped") }
            assertEquals(written.toSet().size, written.size, "written twice")
            assertEquals(began.toLong(), written.size + counted[index], "written or counted, of $tries")
            assertEquals(mapOf(DropCause.NO_ROOM to counted[index]), handle.health.value.droppedBy)
            assertEquals(counted[index], flushed[sink.name]?.count)
            assertEquals(counted[index], sink.entries.sumOf { it.warnsOf ?: 0 })
            assertEquals("after", sink.messages.last())
        }
    }

    @Test
    fun `every log call on a full stack is written or counted and told of`() =
        runTest { assertWrittenOrCounted(LOG) }

    @Test
    fun `every error logged on a full stack is written or counted and told of`() =
        runTest { assertWrittenOrCounted(LOG_ERROR) }

    @Test
    fun `every error logged at a level on a full stack is written or counted and told of`() =
        runTest { assertWrittenOrCounted(LOG_ERROR_AT) }

    @Test
    fun `every error logged at a picked level on a full stack is written or counted and told of`() =
        runTest { assertWrittenOrCounted(LOG_ERROR_PICKED) }

    @Test
    fun `every entry given to the logger itself on a full stack is written or counted and told of`() =
        runTest { assertWrittenOrCounted(LOGGER_LOG) }

    @Test
    fun `an entry pending as a flush meets a full stack is written once`() =
        runTest { assertCountsOnce(FLUSH) { Target(entries = 1) } }

    @Test
    fun `an entry pending as a close meets a full stack is written once`() =
        runTest { assertCountsOnce(CLOSE) { Target(entries = 1) } }

    @Test
    fun `an entry pending as a close of its sink meets a full stack is written once`() =
        runTest { assertCountsOnce(CLOSE_SINK) { Target(entries = 1) } }

    @Test
    fun `an entry of a hold counts once however little stack the flush that ends it found`() =
        runTest { assertCountsOnce(FLUSH) { Target(isHeld = true, entries = 2) } }

    @Test
    fun `an entry of a hold counts once however little stack the close that ends it found`() =
        runTest { assertCountsOnce(CLOSE) { Target(isHeld = true, entries = 2) } }

    @Test
    fun `an entry pending as a flush meets a full stack is not lost by a removal`() = runTest {
        makeTargets { Target(entries = 1) }
        callOnFullStack(FLUSH)

        targets.forEach { it.logger.removeAll() }
        eventually { targets.all { it.hasEnded } }

        assertEquals(emptyList(), targets.flatMap { it.wrong() })
    }

    @Test
    fun `a configure on a full stack changes nothing or all and its removed sinks end`() = runTest {
        makeTargets { Target(entries = 1) }
        callOnFullStack(CONFIGURE)

        val applied = targets.take(tries).filter { it.hasNoSinksInForce }
        assertEquals(answers.take(tries).count { it == Ok(Unit) }, applied.size, "answers: ${answers.toSet()}")
        assertEquals(tries - thrown - applied.size, answers.count { it == Err(ConfigError.NoRoom) })
        targets.forEach { val _ = it.logger.awaitFlushed() }
        eventually { applied.all { it.hasEnded && it.logger.sinks.value.isEmpty() } }
        assertEquals(emptyList(), targets.flatMap { it.wrong() })
    }

    /** That each call returns a typed answer and a later flush finds every entry of its logger written or counted. */
    private suspend fun assertCountsOnce(calling: Int, target: () -> Target) {
        makeTargets(target)
        callOnFullStack(calling)

        val answered = answers.take(tries).filterNotNull()
        val refused = answered.count { it == Err(FlushError.NoRoom) || it == Err(CloseError.NoRoom) }
        assertTrue(refused > 0, "none was refused")
        assertEquals(tries - thrown, answered.size)

        targets.forEach { val _ = it.logger.awaitFlushed() }
        assertEquals(emptyList(), targets.flatMap { it.wrong() })
    }

    private companion object {
        // What to call on a full stack. Numbers, as reading the entry of an enum is a call.
        const val LOG = 0
        const val FLUSH = 1
        const val CLOSE = 2
        const val CLOSE_SINK = 3
        const val LOG_ERROR = 4
        const val LOG_ERROR_AT = 5
        const val LOG_ERROR_PICKED = 6
        const val LOGGER_LOG = 7
        const val CONFIGURE = 8

        const val FRAMES = 40

        // How many calls of one test the engine may refuse before their first step. Three at most were seen.
        const val MOST_REFUSED = 4
        const val WARM = 3
        const val MOST_CALLS = FRAMES / 2 + WARM
        const val MOST_ENTRIES = 10_000
    }
}
