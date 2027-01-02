package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.result.isError
import com.fromwau.kern.test.support.eventually
import kotlin.js.js
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class OwnRangeErrorJsTest {
    @Test
    fun `a configure whose block throws a RangeError of its own returns NoRoom`() {
        val logger = testLogger()

        assertEquals(Err(ConfigError.NoRoom), logger.configure { js("'x'.repeat(-1)") })
        assertEquals(emptyList(), logger.sinks.value)
    }

    // The example that the docs give.
    @Test
    fun `a configure whose block makes an array of a negative size returns NoRoom`() {
        val logger = testLogger()

        assertEquals(Err(ConfigError.NoRoom), logger.configure { config -> config.also { val _ = ByteArray(-1) } })
    }
}

class OwnRangeErrorOfSinkJsTest {
    private var isRefusing = false
    private val thrown = mutableListOf<Throwable>()
    private val sink = Recorder(onWrite = { overflow() }, onClose = { overflow() })
    private val logger = testLogger()
    private val installed = logger.addOrFail(sink)

    // As a write or a close does that runs out of stack halfway.
    private fun overflow() {
        try {
            js("'x'.repeat(-1)")
        } catch (e: Throwable) {
            thrown += e
            throw e
        }
    }

    @AfterTest
    fun cleanup() = logger.removeAll()

    @Test
    fun `a write that throws a RangeError is a failed write`() {
        logger.tag("app").i { "entry" }

        assertLost(logger.flush().errorOrNull())
        assertEquals(1, sink.attempts)
    }

    @Test
    fun `an entry is lost to what its write threw where there was no room to note that`() {
        logger.tag("app").i { "entry" }
        refuseNotes()

        assertEquals(Err(FlushError.NoRoom), logger.flush())
        isRefusing = false

        assertLost(logger.flush().errorOrNull())
        assertEquals(1, sink.attempts)
    }

    @Test
    fun `a close fails with what the sink threw where there was no room to note that`() {
        refuseNotes()

        assertEquals(Err(CloseError.NoRoom), installed.close())
        isRefusing = false

        assertTrue(installed.close().isError())
        assertEquals(1, sink.closes)
        assertEquals(SinkError.Dropped(Thrown(thrown.single())), installed.health.value.lastError)
    }

    private fun assertLost(error: FlushError?) {
        val lost = assertIs<FlushError.Lost>(error).lost.values.single()
        assertEquals(1, lost.count)
        assertEquals(SinkError.Dropped(Thrown(thrown.single())), lost.lastError)
        assertEquals(0, installed.queued)
    }

    /** Has the runner find no room to note how a call ended, for as long as [isRefusing]. */
    private fun refuseNotes() {
        isRefusing = true
        val refuse: (dynamic, () -> Boolean) -> Unit = js(
            """(function (runner, isRefusing) {
                for (var field in runner) for (var name in runner[field]) if (name.indexOf('answered_') === 0) {
                    var books = runner[field];
                    var answered = books[name];
                    books[name] = function () {
                        if (isRefusing()) throw new RangeError('Maximum call stack size exceeded');
                        return answered.apply(books, arguments);
                    };
                    return;
                }
                throw new Error('no note to refuse');
            })""",
        )
        refuse(installed.runner) { isRefusing }
    }
}

class StackTracesNodeTest {
    private val traces = StackTraces()

    @AfterTest
    fun cleanup() = traces.reset()

    @Test
    fun `Node tells the frames in which a leak is looked for`() {
        traces.limitTo(frames = 2)

        assertTrue(traces.tellsFrames())
    }
}

class FullConfigureJsTest {
    private fun fill(): Int = fill() + 1

    @Test
    fun `a configure whose block fills the stack returns NoRoom`() {
        val logger = testLogger()

        assertEquals(Err(ConfigError.NoRoom), logger.configure { config -> config.also { val _ = fill() } })
        assertEquals(emptyList(), logger.sinks.value)
    }
}

// Two of the 8 full stacks each, as all at once would take Mocha's 2 seconds on a busy runner.

class NoRoomEvenJsTest : NoRoomJsTest(firstStack = 0)

class NoRoomOddJsTest : NoRoomJsTest(firstStack = 1)

class NoRoomNextEvenJsTest : NoRoomJsTest(firstStack = 2)

class NoRoomNextOddJsTest : NoRoomJsTest(firstStack = 3)

/**
 * Calls to the logger from each of the innermost frames of full stacks. JS alone, as Kotlin on Wasm cannot catch the
 * engine's error for one.
 *
 * @param firstStack how many frames of another size the first stack begins with, which has it end at another place.
 */
abstract class NoRoomJsTest(private val firstStack: Int) {
    /** A logger for one call, with two sinks or more, so that a call can run out of room between them. */
    private class Target(
        isHeld: Boolean = false,
        private val entries: Int = 0,
        hasDeafSink: Boolean = false,
        onWrite: (LogEntry) -> Unit = {},
    ) {
        val logger = testLogger()

        // In the first alone, as the report of a failure goes to the other as an entry, which that could lose as well.
        val sinks = listOf(Recorder("first", onWrite = onWrite), Recorder("second"))
        val installed: List<InstalledSink>
        val log = logger.tag("app")

        // Before the others in the list, and takes none of the entries.
        private val deaf = Recorder("deaf")

        init {
            if (hasDeafSink) {
                val _ = logger.addOrFail(deaf, SinkConfig(LogLevel.WTF))
            }
            installed = sinks.map { logger.addOrFail(it) }
            if (isHeld) logger.holdUntilConfigured()
            repeat(entries) { log.i { "entry $it" } }
        }

        val hasEnded: Boolean
            get() = installed.all { it.state.value is SinkState.Done }

        val hasNoSinksInForce: Boolean
            get() = logger.inForce.sinks.isEmpty()

        /** What each sink wrote and lost, where that is not every entry once, or a note that it may have lost some. */
        fun wrong(): List<String> = deaf.messages + sinks.zip(installed) { sink, handle ->
            val written = sink.messages.filter { it.startsWith("entry") }
            val health = handle.health.value
            "${sink.name}: $written written, $health, ${handle.queued} queued, ${handle.state.value}".takeIf {
                written.toSet().size != written.size || !health.accountsFor(entries, written.size) || handle.queued != 0
            }
        }.filterNotNull()

        val hasNoted: Boolean
            get() = installed.any { it.health.value.hadNoRoom }

        /** What is wrong of a log call to this, which is to be there once, or noted and told of. */
        suspend fun wrongAfterLog(hasThrown: Boolean): List<String> {
            log.i { "after" }
            val flushed = (logger.awaitFlushed().errorOrNull() as? FlushError.Lost)?.lost.orEmpty()
            return sinks.zip(installed) { sink, handle ->
                val written = sink.entries.filter { it.tag == "app" && it.message != "after" }.map { it.message }
                val health = handle.health.value
                val expected = SinkError.Lost(0, hadNoRoom = true).takeIf { health.hadNoRoom }
                val isRight = written.size <= 1 && (written.size == 1 || hasThrown || health.hadNoRoom) &&
                    health == SinkHealth(hadNoRoom = health.hadNoRoom) &&
                    flushed[sink.name] == expected &&
                    sink.entries.any { it.warnsOfNoRoom } == health.hadNoRoom &&
                    sink.messages.last() == "after"
                "${sink.name}: ${sink.messages}, $health, $flushed, thrown: $hasThrown".takeUnless { isRight }
            }.filterNotNull()
        }
    }

    // Plain fields and arrays, as noting a call must need no room either.
    private var calling = LOG
    private var targets = emptyArray<Target>()
    private var loggers = emptyArray<Logger>()
    private var logs = emptyArray<TaggedLogger>()
    private var handles = emptyArray<InstalledSink>()
    private var framesLeft = 0

    /** Only each frame of a full stack whose number this divides makes a call. */
    private var apart = 1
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

    private val traces = StackTraces()

    @AfterTest
    fun cleanup() {
        traces.reset()
        targets.forEach { it.logger.removeAll() }
    }

    /** Runs [test], then has its targets end: the next test shares their dispatcher, and its waits have a limit. */
    private fun targetTest(test: suspend () -> Unit) = runTest {
        test()
        endTargets()
    }

    private suspend fun endTargets() {
        targets.forEach { it.logger.removeAll() }
        eventually { targets.all { it.hasEnded } }
    }

    /** Fills the stack, then makes calls in the innermost frames on the way back, as [apart] says. */
    private fun fillThenCall(): Int = try {
        fillThenCall() + 1
    } catch (_: Throwable) {
        if (framesLeft > 0) {
            framesLeft -= 1
            val before = tries
            try {
                if (framesLeft % apart == 0) callHere()
            } catch (e: dynamic) {
                // Of anything, as the check for a Throwable is a call, which would lose what was thrown here.
                if (tries > before) throws[tries - 1] = e
            }
            throw FullStack
        }
        0
    }

    /** [fillThenCall] behind so many [frames] of another size. */
    private fun fillBehind(frames: Int): Int = if (frames == 0) fillThenCall() else fillBehind(frames - 1) + 1

    private fun callHere() {
        // Each call is one step on what was looked up before, so whatever is thrown from here on comes from it.
        tries += 1
        when (calling) {
            LOG -> logs[tries - 1].i(message = message)
            LOG_THROWABLE -> logs[tries - 1].e(FullStack, message = message)
            LOG_ERROR -> failure.logError(logs[tries - 1], message = message)
            LOG_ERROR_AT -> failure.logError(logs[tries - 1], level = level, message = message)
            LOG_ERROR_PICKED -> failure.logError(logs[tries - 1], level = pick, message = message)
            LOGGER_LOG -> loggers[tries - 1].log("app", level, message = message)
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
     * right above the caller, and in the first line of it. A throw further down came from its `catch`. Null also where
     * the engine does not tell that much of a trace.
     */
    private fun leak(): String? {
        if (!traces.tellsFrames()) return null
        js("Error").prepareStackTrace = { _: dynamic, frames: dynamic ->
            val steps = frames[0].getLineNumber() - frames[0].getEnclosingLineNumber()
            "${frames[0].getFunctionName()} +$steps < ${frames[1].getFunctionName()}"
        }
        return throws.filterNotNull().map { it.asDynamic().stack as String }.firstOrNull { trace ->
            val lines = trace.substringAfter("+").substringBefore(" ").toInt()
            // Older engines name the caller itself. The first line of code is the second where a comment of the compiler's
            // is ahead of it, and sets a variable in each of these functions, which cannot throw.
            "callHere" !in trace.substringBefore("+") && ("callHere" !in trace.substringAfter("<") || lines > 2)
        }
    }

    private fun callOnFullStack(calling: Int) {
        this.calling = calling
        val _ = FullStack
        // What leak looks at.
        traces.limitTo(frames = 2)
        // V8 compiles a function at its first call, for which so full a stack has no room.
        repeat(WARM) { callHere() }
        repeat(STACKS) { stack ->
            framesLeft = FRAMES * apart
            val _ = fillBehind(firstStack + CLASSES * stack)
        }
        assertTrue(tries > MOST_CALLS / 2, "only $tries calls were made")
        assertEquals(null, leak(), "threw from inside the logger")
        assertTrue(thrown <= MOST_REFUSED, "$thrown of $tries were refused")
    }

    private fun makeTargets(target: () -> Target) {
        targets = Array(MOST_CALLS) { target() }
        loggers = Array(targets.size) { targets[it].logger }
        logs = Array(targets.size) { targets[it].log }
        handles = Array(targets.size) { targets[it].installed[0] }
    }

    /** That each entry one kind of log call logs is written once, or that a sink without it says that it lost some. */
    private suspend fun assertWrittenOrNoted(calling: Int) {
        makeTargets { Target() }
        callOnFullStack(calling)
        assertTrue(targets.any { it.hasNoted }, "nothing had no room")

        val wrong = targets.take(tries).flatMapIndexed { index, target ->
            target.wrongAfterLog(hasThrown = throws[index] != null)
        }

        assertEquals(emptyList(), wrong)
    }

    @Test
    fun `every log call on a full stack is written or noted as lost and told of`() =
        targetTest { assertWrittenOrNoted(LOG) }

    @Test
    fun `every throwable logged on a full stack is written or noted as lost and told of`() =
        targetTest { assertWrittenOrNoted(LOG_THROWABLE) }

    @Test
    fun `every error logged on a full stack is written or noted as lost and told of`() =
        targetTest { assertWrittenOrNoted(LOG_ERROR) }

    @Test
    fun `every error logged at a level on a full stack is written or noted as lost and told of`() =
        targetTest { assertWrittenOrNoted(LOG_ERROR_AT) }

    @Test
    fun `every error logged at a picked level on a full stack is written or noted as lost and told of`() =
        targetTest { assertWrittenOrNoted(LOG_ERROR_PICKED) }

    @Test
    fun `every entry given to the logger itself on a full stack is written or noted as lost and told of`() =
        targetTest { assertWrittenOrNoted(LOGGER_LOG) }

    @Test
    fun `an entry pending as a flush meets a full stack is written once`() =
        targetTest { assertCountsOnce(FLUSH) { Target(entries = 1) } }

    @Test
    fun `an entry pending as a close meets a full stack is written once`() =
        targetTest { assertCountsOnce(CLOSE) { Target(entries = 1) } }

    @Test
    fun `an entry pending as a close of its sink meets a full stack is written once`() =
        targetTest { assertCountsOnce(CLOSE_SINK) { Target(entries = 1) } }

    @Test
    fun `an entry of a hold counts once however little stack the flush that ends it found`() =
        targetTest { assertCountsOnce(FLUSH) { Target(isHeld = true, entries = 3) } }

    @Test
    fun `an entry of a hold counts once however little stack the close that ends it found`() =
        targetTest { assertCountsOnce(CLOSE) { Target(isHeld = true, entries = 3) } }

    @Test
    fun `an entry of a hold that a first sink does not take reaches the others once`() =
        targetTest { assertCountsOnce(FLUSH) { Target(isHeld = true, entries = 2, hasDeafSink = true) } }

    @Test
    fun `a flush with room goes on after one that met a full stack`() = targetTest {
        makeTargets { Target(entries = 1) }
        callOnFullStack(FLUSH)

        val answered = targets.map { it.logger.flush() }

        assertEquals(setOf<Any?>(Ok(Flushed.FullyWritten)), answered.toSet())
        assertEquals(emptyList(), targets.flatMap { it.wrong() })
    }

    @Test
    fun `a flush on a full stack begins no write that has no room`() = targetTest { assertWritesOrKeeps() }

    @Test
    fun `a flush near a full stack begins no write that has no room`() = targetTest {
        apart = 10
        assertWritesOrKeeps()
    }

    /**
     * That a flush has the entry written, by a sink that needs some stack too, or leaves it queued for the next one.
     */
    private fun assertWritesOrKeeps() {
        makeTargets { Target(entries = 1, onWrite = { val _ = descend(SINK_FRAMES) }) }
        callOnFullStack(FLUSH)

        val answered = answers.take(tries).filterNotNull().toSet()
        assertEquals(emptySet(), answered - setOf(Err(FlushError.NoRoom), Ok(Flushed.FullyWritten)))
        assertTrue(Err(FlushError.NoRoom) in answered, "none was refused")
        assertEquals(setOf<Any?>(Ok(Flushed.FullyWritten)), targets.map { it.logger.flush() }.toSet())
        assertEquals(emptyList(), targets.flatMap { it.wrong() })
    }

    @Test
    fun `an entry whose write ran out of stack halfway is lost once and to that`() = targetTest {
        apart = 25
        makeTargets { Target(entries = 1, onWrite = { val _ = descend(DEEP_SINK_FRAMES) }) }
        callOnFullStack(FLUSH)

        val later = targets.map { it.logger.flush() }

        val failed = (answers.take(tries).filterNotNull() + later).filter {
            it != Err(FlushError.NoRoom) && it != Ok(Flushed.FullyWritten)
        }
        val causes = failed.flatMap { assertIs<FlushError.Lost>((it as Result<*, *>).errorOrNull()).lost.values }
            .map { assertIs<Thrown>(assertIs<SinkError.Dropped>(it.lastError).error).throwable }
        assertEquals(emptyList(), causes.filterNot { it.isNoRoom })
        assertEquals(emptyList(), targets.flatMap { it.wrong() })
    }

    private fun descend(frames: Int): Int = if (frames == 0) 0 else descend(frames - 1) + 1

    @Test
    fun `an entry pending as a flush meets a full stack is not lost by a removal`() = targetTest {
        makeTargets { Target(entries = 1) }
        callOnFullStack(FLUSH)

        endTargets()

        assertEquals(emptyList(), targets.flatMap { it.wrong() })
    }

    @Test
    fun `a configure on a full stack changes nothing or all and its removed sinks end`() = targetTest {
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
        assertClosesOnce(calling)
    }

    /** That a call closed each sink it is for once where it says so, and no sink twice. */
    private fun assertClosesOnce(calling: Int) {
        val onceClosed = when (calling) {
            CLOSE -> listOf(1, 1)
            CLOSE_SINK -> listOf(1, 0)
            else -> listOf(0, 0)
        }
        val wrong = targets.mapIndexedNotNull { index, target ->
            val closes = target.sinks.map { it.closes }
            val isNoneTwice = target.sinks.indices.all { closes[it] <= onceClosed[it] }
            val isRight = if (answers[index] == Ok(Unit)) closes == onceClosed else isNoneTwice
            "$closes closes for ${answers[index]}".takeUnless { isRight }
        }
        assertEquals(emptyList(), wrong)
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
        const val LOG_THROWABLE = 9

        // One class for each first stack, and as far apart are the stacks of one class.
        const val CLASSES = 4
        const val STACKS = 2
        const val FRAMES = 40

        // How deep the write of a sink goes, which has it need more stack than the logger's calls around it.
        const val SINK_FRAMES = 30

        // More than the logger makes sure of.
        const val DEEP_SINK_FRAMES = 3000

        // How many of the 80 calls of one test the engine may refuse before their first step, which nothing in the
        // logger can catch. In 48 runs of each test on Node 22 to 26 it refused at most 10.
        const val MOST_REFUSED = 20
        const val WARM = 3
        const val MOST_CALLS = STACKS * FRAMES + WARM
    }
}
