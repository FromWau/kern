@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.terminal.Stream
import com.fromwau.kern.terminal.WriteError
import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.time.measureTimedValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/** What a flush or close says of console lines that Node.js has taken but not written yet. */
class HandoverNodeTest {
    private val reports = Reports()
    private val logger = testLogger(reports)
    private val log = logger.tag("app")

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    private fun holding(stdout: Boolean = true, test: suspend TestScope.(HeldStream) -> Unit) = runTest {
        val stream = HeldStream(stdout)
        try {
            test(stream)
        } finally {
            stream.release()
        }
    }

    private fun held(name: String, count: Int) = Ok(Flushed.StillQueued(mapOf(name to Pending.TimedOut(count))))

    private val written = Ok(Flushed.FullyWritten)

    @Test
    fun `a flush without time counts the lines Node still holds`() = holding { stdout ->
        val _ = logger.addOrFail(PlatformSink())
        (1..3).forEach { log.i { "held $it" } }

        assertEquals(written, logger.flush())
        assertEquals<Any>(held("platform", 3), logger.awaitFlushed(Duration.ZERO))

        stdout.release()
        assertEquals<Any>(written, logger.awaitFlushed())
    }

    @Test
    fun `a close without time reports the lines Node still holds and drops none`() = holding { stdout ->
        val installed = logger.addOrFail(PlatformSink())
        (1..3).forEach { log.i { "held $it" } }

        assertEquals<Any>(Ok(Unit), logger.close())
        assertEquals<Any>(installed.closeFailed(SinkError.TimedOut(3)), logger.awaitClosed(Duration.ZERO))
        assertEquals(0, installed.health.value.dropped)

        stdout.release()
        assertEquals<Any>(Ok(Unit), logger.awaitClosed())
    }

    @Test
    fun `a wait goes on until Node answers`() = holding { stdout ->
        val _ = logger.addOrFail(PlatformSink())
        log.i { "held" }
        val closed = async { logger.awaitClosed(1.minutes) }
        assertEquals<Any>(held("platform", 1), logger.awaitFlushed(20.milliseconds))
        assertFalse(closed.isCompleted)

        stdout.release()

        assertEquals<Any>(Ok(Unit), closed.await())
    }

    @Test
    fun `a wait with an idle time goes on while Node answers for lines and ends once it does not`() = holding { stdout ->
        val _ = logger.addOrFail(PlatformSink())
        (1..8).forEach { log.i { "held $it" } }
        val flushed = async {
            measureTimedValue { logger.awaitFlushed(1.minutes, 300.milliseconds) }
        }

        repeat(6) {
            realDelay(100.milliseconds)
            // The line, and the empty write whose answer says that the line is out.
            repeat(2) { stdout.releaseOne() }
        }

        (val left = value, val took = duration) = flushed.await()
        assertEquals<Any>(held("platform", 2), left)
        assertTrue(took > 600.milliseconds, "gave up after $took, while Node still answered")
        assertTrue(took < 30.seconds, "waited $took")
    }

    @Test
    fun `a stream that holds nothing of the sink is not waited for`() = holding {
        val _ = logger.addOrFail(PlatformSink())
        log.w { "to standard error" }

        assertEquals<Any>(written, logger.awaitFlushed())
    }

    @Test
    fun `standard error is waited for too`() = holding(stdout = false) { stderr ->
        val _ = logger.addOrFail(PlatformSink())
        log.w { "held" }
        log.i { "to standard output" }

        assertEquals<Any>(held("platform", 1), logger.awaitFlushed(Duration.ZERO))

        stderr.release()
        assertEquals<Any>(written, logger.awaitFlushed())
    }

    @Test
    fun `a logger does not wait for the lines of another`() = holding {
        val _ = logger.addOrFail(PlatformSink())
        log.i { "held" }
        val other = testLogger()
        val _ = other.addOrFail(PlatformSink())

        assertEquals(written, logger.flush())
        assertEquals<Any>(written, other.awaitFlushed())
        assertEquals<Any>(held("platform", 1), logger.awaitFlushed(Duration.ZERO))
    }

    @Test
    fun `the lines of a removed sink are waited for`() = holding { stdout ->
        val removed = logger.addOrFail(PlatformSink())
        log.i { "held" }
        assertEquals(written, logger.flush())
        logger.removeOrFail(removed.sink)
        eventually { removed.state.value == SinkState.Done.Closed }

        assertEquals<Any>(held("platform", 1), logger.awaitFlushed(Duration.ZERO))
        assertEquals<Any>(removed.closeFailed(SinkError.TimedOut(1)), logger.awaitClosed(Duration.ZERO))

        stdout.release()
        assertEquals<Any>(Ok(Unit), logger.awaitClosed())
    }

    @Test
    fun `lines Node could not write count as lost`() = holding { stdout ->
        val installed = logger.addOrFail(PlatformSink())
        log.i { "one" }
        log.i { "two" }
        assertEquals(written, logger.flush())

        stdout.fail("EPIPE")

        assertEquals<Any>(Err(FlushError.Lost(mapOf("platform" to 2), emptyMap())), logger.awaitFlushed())
        val health = installed.health.value
        assertEquals(2, health.dropped)
        assertEquals(SinkError.Dropped(WriteError.BrokenPipe(Stream.Out)), health.lastError)
        assertEquals<Any>(installed.closeFailed(SinkError.Lost(2)), logger.awaitClosed())
        assertEquals(
            listOf("kern.logger: sink \"platform\" lost lines it had taken: Dropped(error=BrokenPipe(stream=Out))"),
            reports,
        )
    }

    @Test
    fun `lines of a removed sink that Node could not write count as lost`() = holding { stdout ->
        val removed = logger.addOrFail(PlatformSink())
        log.i { "one" }
        assertEquals(written, logger.flush())
        logger.removeOrFail(removed.sink)
        eventually { removed.state.value == SinkState.Done.Closed }

        stdout.fail("EPIPE")

        assertEquals<Any>(removed.closeFailed(SinkError.Lost(1)), logger.awaitClosed())
        assertEquals<Any>(removed.closeFailed(SinkError.Lost(1)), logger.awaitClosed())
    }

    @Test
    fun `a warning about dropped entries that Node could not write is no loss and comes again`() = holding { stdout ->
        val stderr = HeldStream(stdout = false)
        try {
            val installed = logger.addOrFail(PlatformSink())
            installed.lose(4)
            log.i { "after" }
            assertEquals<Any>(Err(FlushError.Lost(mapOf("platform" to 4), emptyMap())), logger.flush())

            stdout.release()
            stderr.fail("EPIPE")

            assertEquals<Any>(written, logger.awaitFlushed())
            assertEquals(4, installed.pendingGap)
        } finally {
            stderr.release()
        }
    }

    @Test
    fun `a sink that wraps the platform sink is waited for under its own name`() = holding {
        class Wrapper(inner: LogSink) : LogSink by inner {
            override val name = "wrapper"
        }

        val _ = logger.addOrFail(Wrapper(PlatformSink()))
        log.i { "held" }

        assertEquals<Any>(held("wrapper", 1), logger.awaitFlushed(Duration.ZERO))
    }

    @Test
    fun `lines Node holds add to the entries a close drops`() = holding {
        class Refusing(private val inner: LogSink) : LogSink by inner {
            override val onFailure = SinkFailure.Retry()

            override fun write(entry: LogEntry, config: SinkConfig) =
                if (entry.message == "refused") Err(refused) else inner.write(entry, config)
        }

        val installed = logger.addOrFail(Refusing(PlatformSink()))
        log.i { "held" }
        log.i { "refused" }
        val _ = logger.flush()

        assertEquals<Any>(installed.closeFailed(SinkError.TimedOut(2)), logger.awaitClosed(Duration.ZERO))
        assertEquals(1, installed.health.value.dropped)
    }

    /** Writes each entry of a call through a [PlatformSink], then does [andThen]. */
    private fun throughPlatformSink(name: String, andThen: suspend () -> Unit = {}): LogSink {
        val inner = PlatformSink()
        return SuspendingSink(name, gather = 1.minutes) { entries, config ->
            entries.forEach { val _ = inner.write(it, config) }
            andThen()
            Ok(Unit)
        }
    }

    @Test
    fun `a removed sink leaves draining once it is closed though Node holds its lines`() = holding { stdout ->
        val removed = logger.addOrFail(PlatformSink())
        log.i { "held" }
        assertEquals(written, logger.flush())
        logger.removeOrFail(removed.sink)

        eventually { removed.state.value == SinkState.Done.Closed }
        assertEquals(emptyList(), logger.draining.value)
        assertEquals(emptyList(), logger.abandoned.value)
        assertEquals<Any>(held("platform", 1), logger.awaitFlushed(Duration.ZERO))

        stdout.release()
        assertEquals<Any>(Ok(Unit), logger.awaitClosed())
    }

    @Test
    fun `an abandoned sink whose lines Node holds is listed as abandoned and only once`() = holding {
        val mayEnd = CompletableDeferred<Unit>()
        val logger = testLogger(retireTimeout = 50.milliseconds)
        // Every call has taken an hour as it begins, so the removal finds this one hanging at once.
        val anHourAgo = object : TimeSource {
            override fun markNow(): TimeMark = TimeSource.Monotonic.markNow() - 1.hours
        }
        logger.callClock.store(anHourAgo)
        val removed = logger.addOrFail(throughPlatformSink("stuck") { withContext(NonCancellable) { mayEnd.await() } })
        logger.tag("app").i { "held" }
        val _ = logger.flush()
        logger.removeOrFail(removed.sink)
        eventually { removed.state.value == SinkState.Done.Abandoned }

        repeat(4) { val _ = logger.flush() }

        assertEquals(listOf(removed), logger.abandoned.value)
        assertEquals(emptyList(), logger.draining.value)
        val _ = mayEnd.complete(Unit)
        eventually { logger.abandoned.value.isEmpty() }
    }

    @Test
    fun `a warning Node could not write is no loss of a suspending sink either`() = holding(stdout = false) { stderr ->
        val installed = logger.addOrFail(throughPlatformSink("remote"))
        installed.lose(2)
        log.w { "after" }
        assertEquals<Any>(Err(FlushError.Lost(mapOf("remote" to 2), emptyMap())), logger.flush())

        stderr.fail("EPIPE")

        assertEquals(3, installed.health.value.dropped)
        assertEquals(3, installed.pendingGap)
        assertEquals<Any>(Err(FlushError.Lost(mapOf("remote" to 1), emptyMap())), logger.awaitFlushed())
    }
}
