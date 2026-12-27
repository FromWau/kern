package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.terminal.Stream
import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.test.runTest

/** What a flush or close answers on a nearly full stack, asked for directly, as no target but the JVM fills one well. */
class WithoutRoomTest {
    private val logger = testLogger()

    @AfterTest
    fun cleanup() = logger.removeAll()

    private fun stillQueued(count: Int) =
        Ok(Flushed.StillQueued(mapOf("recorder" to Pending.TimedOut(count))))

    @Test
    fun `a logger with nothing left to do answers that all is written`() = runTest {
        val _ = logger.addOrFail(Recorder())
        logger.tag("app").i { "written" }
        val _ = logger.awaitFlushed()

        assertEquals(Ok(Flushed.FullyWritten), logger.flushedNothing())
    }

    @Test
    fun `entries queued and held are reported and none is written or dropped`() = runTest {
        val sink = Recorder(
            onFailure = SinkFailure.Retry(10.minutes),
            failWith = { attempt, _ -> refused.takeIf { attempt == 1 } },
        )
        val installed = logger.addOrFail(sink)
        logger.tag("app").i { "queued" }
        eventually { sink.attempts == 1 && installed.isAsleep }
        logger.holdUntilConfigured()
        logger.tag("app").i { "held" }

        assertEquals(stillQueued(2), logger.flushedNothing())
        assertEquals(
            Err(CloseError(mapOf("recorder" to listOf(SinkError.TimedOut(2))))),
            logger.closedNothing(),
        )
        assertEquals(1, installed.queued)
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        assertEquals(listOf("queued", "held"), sink.messages)
    }

    @Test
    fun `a loss is hinted at and left for the next flush also once its sink is removed`() = runTest {
        val sink = Recorder(failWith = { _, _ -> refused })
        val installed = logger.addOrFail(sink)
        logger.tag("app").i { "lost" }
        eventually { installed.health.value.dropped == 1L }

        assertEquals(stillQueued(0), logger.flushedNothing())
        logger.configure { LoggerConfig(emptyList()) }.assertSuccess()
        eventually { installed.isDone }
        assertEquals(stillQueued(0), logger.flushedNothing())
        assertEquals(setOf("recorder"), logger.closedNothing().let { (it as Err).error.errors.keys })
        assertEquals(Err(FlushError.Lost(mapOf("recorder" to 1L), emptyMap())), logger.awaitFlushed())
    }

    @Test
    fun `an entry whose log call failed is hinted at though nothing counted it yet`() = runTest {
        val _ = logger.addOrFail(Recorder())
        logger.failAt = { if (it == Logger.Step.OFFERING) error("full") }
        logger.tag("app").i { "lost" }
        logger.failAt = null

        assertEquals(stillQueued(0), logger.flushedNothing())
        assertEquals(Err(FlushError.Lost(mapOf("recorder" to 1L), emptyMap())), logger.awaitFlushed())
        assertEquals(Ok(Flushed.FullyWritten), logger.flushedNothing())
    }

    @Test
    fun `lines Node still holds are reported where the call would wait for them`() = runTest {
        val installed = logger.addOrFail(Recorder())
        installed.givenToNode(internalEntry(LogLevel.INFO, "held"), Stream.Out) { true }

        assertEquals(stillQueued(1), logger.flushedNothing(waitsForNode = true))
        assertEquals(installed.closeFailed(SinkError.TimedOut(1)), logger.closedNothing(waitsForNode = true))
        assertEquals(Ok(Flushed.FullyWritten), logger.flushedNothing())
    }
}
