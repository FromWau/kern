package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest

/** A sink that was closed stays so until something is written to it. */
class ClosedSinkTest {
    private val logger = testLogger()

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    @Test
    fun `a sink is closed once after its last write however often it is asked for`() = runTest {
        val sink = Recorder()
        val installed = logger.addOrFail(sink)
        logger.tag("app").i { "one" }

        assertEquals(Ok(Unit), logger.awaitClosed())
        assertEquals(Ok(Unit), logger.close())
        assertEquals(Ok(Unit), installed.close())
        assertEquals(1, sink.closes)

        logger.tag("app").i { "two" }
        assertEquals(Ok(Unit), logger.awaitClosed())
        assertEquals(2, sink.closes)
        assertEquals(listOf("one", "two"), sink.messages)
    }

    @Test
    fun `a close of a closed sink returns how that closed`() = runTest {
        var closes = 0
        val sink = object : LogSink by Recorder("failing") {
            override fun close(): EmptyResult<SinkError> {
                closes++
                return Err(refused)
            }
        }
        val installed = logger.addOrFail(sink)

        repeat(2) { assertEquals(installed.closeFailed(refused), logger.awaitClosed()) }

        assertEquals(1, closes)
    }
}
