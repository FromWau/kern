package com.fromwau.kern.logger

import com.fromwau.kern.logger.test.TestSink
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class LogErrorTest {
    private sealed interface FindError : ResultError {
        data class NotFound(val id: Long) : FindError

        data object Offline : FindError
    }

    private val reports = mutableListOf<String>()
    private val logger = testLogger(reports)
    private val sink = TestSink()
    private val log = logger.tag("Users")
    private val notFound: Result<String, FindError> = Err(FindError.NotFound(3))
    private val offline: Result<String, FindError> = Err(FindError.Offline)
    private val found: Result<String, FindError> = Ok("ada")

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    @Test
    fun `an error result is logged at ERROR with its error and returned unchanged`() = runTest {
        val _ = logger.addOrFail(sink)

        val returned = notFound.logError(log) { "lookup failed" }
        val _ = logger.awaitFlushed()

        assertSame(notFound, returned)
        val entry = sink.received.single()
        assertEquals(FindError.NotFound(3), entry.error)
        assertEquals(LogLevel.ERROR, entry.level)
        assertEquals("lookup failed", entry.message)
        assertEquals(emptyMap(), entry.fields)
    }

    @Test
    fun `fields and a fixed level go into the entry`() = runTest {
        val _ = logger.addOrFail(sink)

        notFound.logError(log, "id" to 3, "cached" to false, level = LogLevel.WARN) { "lookup failed" }
        val _ = logger.awaitFlushed()

        val entry = sink.received.single()
        assertEquals(LogLevel.WARN, entry.level)
        assertEquals(mapOf<String, Any?>("id" to 3, "cached" to false), entry.fields)
    }

    @Test
    fun `a level block picks the level by the error`() = runTest {
        val _ = logger.addOrFail(sink)
        val level = { error: FindError ->
            when (error) {
                is FindError.NotFound -> LogLevel.DEBUG
                FindError.Offline -> LogLevel.WTF
            }
        }

        notFound.logError(log, level = level) { "first" }
        offline.logError(log, "try" to 2, level = { if (it is FindError.Offline) LogLevel.WARN else LogLevel.INFO }) {
            "second"
        }
        val _ = logger.awaitFlushed()

        assertEquals(listOf(LogLevel.DEBUG, LogLevel.WARN), sink.received.map { it.level })
        assertEquals(listOf("first", "second"), sink.messages)
        assertEquals(mapOf<String, Any?>("try" to 2), sink.received.last().fields)
    }

    @Test
    fun `OFF logs nothing and builds nothing whether fixed or picked`() = runTest {
        val _ = logger.addOrFail(sink)
        var built = 0

        val fixed = notFound.logError(log, level = LogLevel.OFF) { "never ${++built}" }
        val picked = notFound.logError(log, level = { LogLevel.OFF }) { "never ${++built}" }
        val _ = logger.awaitFlushed()

        assertSame(notFound, fixed)
        assertSame(notFound, picked)
        assertEquals(0, built)
        assertTrue(sink.received.isEmpty())
    }

    @Test
    fun `a success logs nothing and runs neither block`() = runTest {
        val _ = logger.addOrFail(sink)
        var runs = 0

        val fixed = found.logError(log) { "never ${++runs}" }
        val picked = found.logError(
            log,
            level = {
                runs++
                LogLevel.ERROR
            },
        ) { "never ${++runs}" }
        val _ = logger.awaitFlushed()

        assertSame(found, fixed)
        assertSame(found, picked)
        assertEquals(0, runs)
        assertTrue(sink.received.isEmpty())
    }

    @Test
    fun `a level block that throws is reported and the error logged at ERROR`() = runTest {
        val _ = logger.addOrFail(sink)
        val thrown = IllegalStateException("no level")

        val returned = notFound.logError(log, "id" to 3, level = { throw thrown }) { "lookup failed" }
        val _ = logger.awaitFlushed()

        assertSame(notFound, returned)
        val entry = sink.received.single { it.tag == "Users" }
        assertEquals(LogLevel.ERROR, entry.level)
        assertEquals("lookup failed", entry.message)
        assertEquals(mapOf<String, Any?>("id" to 3), entry.fields)
        val report = sink.received.single { it.tag == INTERNAL_TAG }
        assertContains(report.message, "the level of an entry tagged \"Users\" threw")
        assertSame(thrown, report.throwable)
        assertContains(reports.single(), thrown.stackTraceToString())
    }

    @Test
    fun `the fields of the logger are in the entry and those of the call win`() = runTest {
        val _ = logger.addOrFail(sink)
        val bound = log.fields { mapOf("request" to "r1", "id" to 0) }

        notFound.logError(bound, "id" to 3) { "lookup failed" }
        val _ = logger.awaitFlushed()

        assertEquals(mapOf<String, Any?>("request" to "r1", "id" to 3), sink.received.single().fields)
    }
}
