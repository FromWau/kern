@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.time.Clock

// In JavaScript, as Kotlin/Wasm cannot catch the engine's error for a full stack.
private fun returns(block: () -> Unit): Boolean = js("(() => { try { block(); return true; } catch (e) { return false; } })()")

class FullStackWebTest {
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

    private enum class First(
        val before: () -> Unit = {},
        val run: () -> Unit,
    ) {
        LOG(run = { Log.tag("app").i { "deep" } }),
        LOG_AFTER_ANOTHER_LOGGER(before = ::useAnotherLogger, run = { Log.tag("app").i { "deep" } }),
        SINK(run = { val _ = PlatformSink() }),
        LINE(
            before = ::useAnotherLogger,
            run = { val _ = LogFormat.JSON.render(sample) + LogFormat.TEXT.render(sample) },
        ),
    }

    private fun inChild(first: First) {
        when (childOf) {
            "" -> {
                (val exitCode, val output) = runInChild(first.name, "FullStackWebTest")
                assertEquals(0, exitCode, output)
            }
            first.name -> useOnFullStack(first)
            else -> Unit
        }
    }

    private fun useOnFullStack(first: First) {
        first.before()
        var depth = justTooDeep()
        while (depth > 0 && !returns { val _ = atDepth(depth, first.run) }) depth -= STEP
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
        assertContains(LogFormat.TEXT.render(sample), "sample")
        assertContains(LogFormat.JSON.render(sample), "sample")
    }

    /**
     * A depth just too deep for the stack, found in coarse steps, as each try that overflows takes milliseconds. The
     * shallow calls first have the engine compile [atDepth], after which more levels fit: done halfway through the fine
     * steps, that would skip the depths where only a part of loading fits.
     */
    private fun justTooDeep(): Int {
        repeat(WARM_UP) { val _ = atDepth(COARSE_STEP) {} }
        var depth = DEEPEST
        while (depth > 0 && !fits(depth)) depth -= COARSE_STEP
        while (fits(depth)) depth += COARSE_STEP
        return depth
    }

    private fun fits(depth: Int): Boolean = returns { val _ = atDepth(depth) {} }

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
        const val DEEPEST = 20_000
        const val COARSE_STEP = 500
        const val WARM_UP = 5_000

        // Less than loading takes, so one step stops halfway through it.
        const val STEP = 50

        val sample =
            LogEntry(Clock.System.now(), "app", LogLevel.INFO, "sample", mapOf("count" to 1), IllegalStateException())

        fun useAnotherLogger() {
            val own = Logger()
            own.tag("own").i { "own" }
            val _ = own.close()
        }
    }
}
