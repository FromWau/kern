@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertEquals

// In JavaScript, as Kotlin/Wasm cannot catch the engine's error for a full stack.
private fun returns(block: () -> Unit): Boolean = js("(() => { try { block(); return true; } catch (e) { return false; } })()")

class FullStackWebTest {
    // In a process of its own, as no other test may have used the logger there.
    @Test
    fun `a logger first used on a full stack works from then on`() {
        if (childOf.isNotEmpty()) return useOnFullStack()
        (val exitCode, val output) = runInChild("full stack", "FullStackWebTest")
        assertEquals(0, exitCode, output)
    }

    private fun useOnFullStack() {
        var depth = DEEPEST
        while (depth > 0 && !returns { val _ = atDepth(depth) { Log.tag("app").i { "deep" } } }) depth -= STEP
        var last = ""
        val sink = LogSink("last") { entry, _ ->
            last = entry.message
            Ok(Unit)
        }
        Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        Log.tag("app").i { "after" }
        assertEquals(Ok(Flushed.FullyWritten), Log.flush())
        assertEquals("after", last)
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
        const val DEEPEST = 20_000

        // Less than loading takes, so one step stops halfway through it.
        const val STEP = 50
    }
}
