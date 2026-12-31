@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.test.runTest

/** Has Node.js go on after an error in a task, as a browser does. */
private fun goOnAfterErrors(): Unit = js(
    """{
        const g = globalThis;
        g.kernMicrotask = g.queueMicrotask;
        g.kernImmediate = g.setImmediate;
        const guarded = (task) => () => { try { task(); } catch (e) { } };
        g.queueMicrotask = (task) => g.kernMicrotask.call(g, guarded(task));
        g.setImmediate = (task) => g.kernImmediate.call(g, guarded(task));
    }""",
)

private fun endAtErrors(): Unit =
    js("{ globalThis.queueMicrotask = globalThis.kernMicrotask; globalThis.setImmediate = globalThis.kernImmediate; }")

private fun ignoringErrors(task: () -> Unit): Unit = js("{ try { task(); } catch (e) { } }")

class FullStackHostNodeTest {
    private val logger = testLogger()
    private val other = testLogger()
    private var isFilling = true

    @BeforeTest
    fun setUp() = goOnAfterErrors()

    @AfterTest
    fun cleanup() {
        endAtErrors()
        logger.removeAll()
        other.removeAll()
    }

    private fun fill(depth: Int): Int = fill(depth + 1) + 1

    private fun fillOnce() {
        if (!isFilling) return
        isFilling = false
        val _ = fill(0)
    }

    @Test
    fun `another logger writes after a full stack ended a write on its worker`() = runTest {
        val sink = Recorder("other")
        val _ = logger.addOrFail(Recorder("full", onFailure = SinkFailure.Drop(1.milliseconds), onWrite = { fillOnce() }))
        val _ = other.addOrFail(sink)

        logger.log("app", LogLevel.INFO) { "first" }
        // Other tests can have left tasks in the dispatcher that all loggers share, which run before this one.
        eventually { !isFilling }
        realDelay(20.milliseconds)
        other.log("app", LogLevel.INFO) { "second" }
        eventually { sink.messages.isNotEmpty() }

        assertEquals(listOf("second"), sink.messages)
    }

    @Test
    fun `a sink writes again after a full stack ended a write on its worker`() = runTest {
        val sink = Recorder("full", onFailure = SinkFailure.Drop(1.milliseconds), onWrite = { fillOnce() })
        val installed = logger.addOrFail(sink)

        logger.log("app", LogLevel.INFO) { "first" }
        // Other tests can have left tasks in the dispatcher that all loggers share, which run before this one.
        eventually { !isFilling }
        realDelay(20.milliseconds)
        // Again, as the overflow may outlast the first, and the sink drops what comes in its pause after it.
        realDelay(20.milliseconds)
        logger.log("app", LogLevel.INFO) { "second" }
        eventually { "second" in sink.messages }

        assertEquals(0, installed.queued)
        assertEquals(1, sink.messages.count { it == "second" })
    }

    @Test
    fun `a sink writes again after a full stack ended its write in a flush`() = runTest {
        isFilling = false
        val sink = Recorder("full", onFailure = SinkFailure.Drop(1.milliseconds), onWrite = { fillOnce() })
        val installed = logger.addOrFail(sink)
        // Its worker runs and sleeps, as one that starts later ends the broken call as it begins.
        logger.log("app", LogLevel.INFO) { "before" }
        eventually { sink.messages.isNotEmpty() }
        realDelay(20.milliseconds)
        assertEquals(listOf("before"), sink.messages)

        isFilling = true
        logger.log("app", LogLevel.INFO) { "first" }
        ignoringErrors { val _ = logger.flush() }
        realDelay(20.milliseconds)
        // Again, as the overflow may outlast the first, and the sink drops what comes in its pause after it.
        realDelay(20.milliseconds)
        logger.log("app", LogLevel.INFO) { "second" }
        eventually { "second" in sink.messages }

        assertEquals(0, installed.queued)
        assertEquals(1, sink.messages.count { it == "second" })
    }
}
