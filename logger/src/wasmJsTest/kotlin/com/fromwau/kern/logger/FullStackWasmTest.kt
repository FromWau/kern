@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.test.support.realDelay
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.test.runTest

/** Runs [task] as a page runs an event's: it goes on after an error, and returns whether there was one. */
private fun endsInError(task: () -> Unit): Boolean = js("{ try { task(); return false; } catch (e) { return true; } }")

/** What the logger still does once a full stack, which Wasm cannot catch, ended code of the app's that it called. */
class FullStackWasmTest {
    private val logger = testLogger()
    private var isFilling = true

    @AfterTest
    fun cleanup() = logger.removeAll()

    private fun fill(depth: Int): Int = fill(depth + 1) + 1

    private fun fillOnce() {
        if (!isFilling) return
        isFilling = false
        val _ = fill(0)
    }

    @Test
    fun `onReport gets the next report after one that a full stack ended`() = runTest {
        val reports = mutableListOf<String>()
        logger.configure {
            LoggerConfig(
                listOf(ConfiguredSink(Recorder())),
                onReport = { report ->
                    reports += report.text.lineSequence().first()
                    fillOnce()
                },
            )
        }.assertSuccess()

        assertTrue(endsInError { logger.log("app", LogLevel.INFO) { error("first") } })
        realDelay(1.milliseconds)
        logger.log("app", LogLevel.INFO) { error("second") }

        assertEquals(2, reports.size)
    }

    @Test
    fun `a fields block is read again after a full stack ended a run of it`() = runTest {
        val sink = Recorder()
        val _ = logger.addOrFail(sink)
        val log = logger.tag("app").fields {
            fillOnce()
            "id" to 1
        }

        assertTrue(endsInError { log.i { "first" } })
        realDelay(1.milliseconds)
        log.i { "second" }
        val _ = logger.awaitFlushed()

        assertEquals(listOf<Map<String, Any?>>(mapOf("id" to 1)), sink.entries.map { it.fields })
    }

    @Test
    fun `a flush is not refused after a full stack ended the write of one`() = runTest {
        val sink = Recorder(onWrite = { fillOnce() })
        val _ = logger.addOrFail(sink)

        logger.log("app", LogLevel.INFO) { "first" }
        assertTrue(endsInError { val _ = logger.flush() })
        realDelay(1.milliseconds)

        assertEquals(null, (logger.flush().errorOrNull() as? FlushError.CalledFromSink)?.sink)
    }

    @Test
    fun `onReport is not called for what it causes after a flush of its own`() = runTest {
        var calls = 0
        logger.configure {
            LoggerConfig(
                listOf(ConfiguredSink(Recorder())),
                onReport = {
                    calls += 1
                    val _ = logger.flush()
                    logger.log("app", LogLevel.INFO) { error("again") }
                },
            )
        }.assertSuccess()

        logger.log("app", LogLevel.INFO) { error("first") }

        assertEquals(1, calls)
    }
}
