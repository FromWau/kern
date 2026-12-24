@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock

// In JavaScript, as Kotlin/Wasm cannot catch the engine's error for a full stack.
private fun returns(block: () -> Unit): Boolean = js("(() => { try { block(); return true; } catch (e) { return false; } })()")

// Mocha has every error keep its whole stack trace, which takes milliseconds this deep. 10 is Node's own limit.
private fun keepShortStackTraces(): Unit = js("{ Error.stackTraceLimit = 10; }")

class FullStackNodeTest {
    // In a process of its own, as no other test may have used the logger there.
    @Test
    fun `a logger first used on a full stack works from then on`() = inChild(First.LOG)

    @Test
    fun `Log first used on a full stack after another logger works from then on`() =
        inChild(First.LOG_AFTER_ANOTHER_LOGGER)

    @Test
    fun `a sink first made on a full stack leaves the logger working`() = inChild(First.SINK)

    @Test
    fun `a line first rendered on a full stack leaves the format working`() = inChild(First.LINE)

    @Test
    fun `a first entry logged on a full stack leaves the logger working`() = inChild(First.ENTRY)

    @Test
    fun `a message that first throws on a full stack leaves the logger working`() = inChild(First.THROW)

    @Test
    fun `a first flush on a full stack loses nothing and leaves the logger working`() = inChild(First.FLUSH)

    @Test
    fun `a first close on a full stack loses nothing and leaves the logger working`() = inChild(First.CLOSE)

    /** [run] returns whether all of it got done, as a log call returns without a word of what it lost. */
    private enum class First(
        val before: () -> Unit = {},
        /** Whether it may throw at the app where the stack has too little room, as making or rendering may. */
        val mayThrow: Boolean = false,
        val run: () -> Boolean,
    ) {
        LOG(mayThrow = true, run = ::logs),
        LOG_AFTER_ANOTHER_LOGGER(before = ::useAnotherLogger, mayThrow = true, run = ::logs),
        SINK(mayThrow = true, run = { PlatformSink().name.isNotEmpty() }),
        LINE(
            before = {
                useAnotherLogger()
                val _ = sample
            },
            mayThrow = true,
            run = { listOf(LogFormat.JSON, LogFormat.TEXT).all { "count" in it.render(sample) } },
        ),
        ENTRY(before = { val _ = Log }, run = ::logs),
        THROW(
            // With an entry logged before, which has a check of its own.
            before = {
                Log.tag("app").i { "plain" }
                val _ = Log.flush()
            },
            run = {
                Log.tag("app").i { throw deep }
                hasReportedThrow
            },
        ),
        FLUSH(before = { Log.tag("app").i { "plain" } }, run = { Log.flush() == Ok(Flushed.FullyWritten) }),

        // Ok only when no entry was ever lost.
        CLOSE(before = { Log.tag("app").i { "plain" } }, run = { Log.close() == Ok(Unit) }),
    }

    private fun inChild(first: First) {
        when (childOf) {
            "" -> {
                val child = runInChild(first.name, "FullStackNodeTest", STACK_KILOBYTES)
                assertFalse(child.hasFailed, child.output)
            }
            first.name -> useOnFullStack(first)
            else -> Unit
        }
    }

    private fun useOnFullStack(first: First) {
        keepShortStackTraces()
        // Compiled code takes less stack, so more levels fit than before: done now, not between two tries.
        repeat(WARM_UP) {
            val _ = atDepth(WARM_UP_DEPTH) {}
            requireLevels(WARM_UP_DEPTH)
        }
        first.before()
        var isDone = false
        var hadRoom = false
        var threwAtApp = false
        var depth = deepest { requireLevels(TOO_LITTLE) }
        while (depth > 0 && !isDone) {
            val _ = returns {
                val _ = atDepth(depth) {
                    // Caught at that depth too, as an error's way through thousands of calls takes most of the time.
                    hadRoom = returns { requireLevels(ENOUGH) }
                    val shouldReturn = !first.mayThrow && returns { requireLevels(ENOUGH_TO_RETURN) }
                    if (!returns { isDone = first.run() } && shouldReturn) threwAtApp = true
                }
            }
            depth -= STEP
        }
        assertTrue(isDone, "a stack too full once must not break it for good")
        assertFalse(threwAtApp, "a call that found too little room threw at the app")
        assertTrue(hadRoom, "it began with less room than loading can take")
        var last = ""
        val sink = LogSink("last") { entry, _ ->
            last = entry.message
            Ok(Unit)
        }
        Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        // Tells of the entries lost on the full stack.
        val _ = Log.flush()
        Log.tag("app").i { "after" }
        assertEquals(Ok(Flushed.FullyWritten), Log.flush())
        assertEquals("after", last)
        Log.tag("app").i { error("no message") }
        val _ = Log.flush()
        assertContains(last, "<message threw IllegalStateException>")
        assertContains(LogFormat.TEXT.render(sample), "count=1")
        assertContains(LogFormat.JSON.render(sample), "\"count\":1")
    }

    /** The most levels on top of which [block] still has room. */
    private fun deepest(block: () -> Unit): Int {
        val fits = { depth: Int -> returns { val _ = atDepth(depth, block) } }
        var tooDeep = 1
        while (fits(tooDeep)) tooDeep *= 2
        var fitting = 0
        while (tooDeep - fitting > 1) {
            val middle = (fitting + tooDeep) / 2
            if (fits(middle)) fitting = middle else tooDeep = middle
        }
        return fitting
    }

    private fun atDepth(
        depth: Int,
        block: () -> Unit,
    ): Int {
        if (depth == 0) {
            block()
            return 0
        }
        return atDepth(depth - 1, block) + 1
    }

    private companion object {
        // A third of the usual one, as every try that overflows goes through all of it.
        const val STACK_KILOBYTES = 300

        const val WARM_UP = 2_000
        const val WARM_UP_DEPTH = 100

        // Some of what loads is cut off halfway only within three to eight of these levels.
        const val STEP = 3

        // With less, the engine has no room to compile what a call runs first, so none begins to load.
        const val TOO_LITTLE = 250

        // More than a first entry or throw takes, so one that gets done with less began without a check.
        const val ENOUGH = 850

        // On Wasm the engine's error reaches the app with less than 600, as no Kotlin code can catch it there.
        const val ENOUGH_TO_RETURN = 700

        // Made once, as a stack trace taken this deep takes milliseconds.
        val deep = IllegalStateException("deep")

        // Made late, as the clock is one of the things that a first entry loads.
        val sample by lazy {
            LogEntry(Clock.System.now(), "app", LogLevel.INFO, "sample", mapOf("count" to 1), IllegalStateException())
        }

        fun logs(): Boolean {
            Log.tag("app").i { "deep" }
            return hasLogged
        }

        fun useAnotherLogger() {
            val own = Logger()
            own.tag("own").i { "own" }
            val _ = own.close()
        }
    }
}
