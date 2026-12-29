@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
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

    /** How many dropped entries each warning written so far tells of. */
    private val warnings = mutableListOf<Long>()

    private fun noteWarning(entry: LogEntry) {
        if (entry.tag == INTERNAL_TAG) warnings += entry.fields[DROPPED_FIELD] as Long
    }

    private inner class Noting(private val inner: LogSink) : LogSink by inner {
        override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> {
            noteWarning(entry)
            return inner.write(entry, config)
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

        val lost = SinkError.Lost(2, SinkError.Dropped(WriteError.BrokenPipe(Stream.Out)))
        assertEquals<Any>(Err(FlushError.Lost(mapOf("platform" to lost), emptyMap())), logger.awaitFlushed())
        val health = installed.health.value
        assertEquals(2, health.dropped)
        assertEquals(SinkError.Dropped(WriteError.BrokenPipe(Stream.Out)), health.lastError)
        assertEquals<Any>(installed.closeFailed(lost), logger.awaitClosed())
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

        eventually { removed.health.value.dropped == 1L }
        assertEquals(
            listOf("kern.logger: sink \"platform\" lost lines it had taken: Dropped(error=BrokenPipe(stream=Out))"),
            reports,
        )
        assertEquals<Any>(Ok(Unit), logger.awaitClosed())
    }

    @Test
    fun `a warning about dropped entries that Node could not write is no loss and comes again`() = holding { stdout ->
        val stderr = HeldStream(stdout = false)
        try {
            val installed = logger.addOrFail(Noting(PlatformSink()))
            installed.lose(4)
            log.i { "after" }
            assertEquals<Any>(Err(FlushError.Lost(mapOf("platform" to SinkError.Lost(4)), emptyMap())), logger.flush())

            stdout.release()
            stderr.fail("EPIPE")

            val _ = logger.awaitFlushed()
            val _ = logger.awaitClosed()
            assertEquals(listOf(4L, 4L), warnings)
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

        assertEquals<Any>(
            installed.closeFailed(SinkError.TimedOut(2), SinkError.Lost(1, refused)),
            logger.awaitClosed(Duration.ZERO),
        )
        assertEquals(1, installed.health.value.dropped)
    }

    /** Writes each entry of a call through a [PlatformSink], then does [andThen]. */
    private fun throughPlatformSink(name: String, andThen: suspend () -> Unit = {}): LogSink {
        val inner = PlatformSink()
        return SuspendingSink(name, gather = 1.minutes) { entries, config ->
            entries.forEach {
                noteWarning(it)
                val _ = inner.write(it, config)
            }
            andThen()
            Ok(Unit)
        }
    }

    @Test
    fun `a removed sink is closed though Node holds its lines`() = holding { stdout ->
        val removed = logger.addOrFail(PlatformSink())
        log.i { "held" }
        assertEquals(written, logger.flush())
        logger.removeOrFail(removed.sink)

        eventually { removed.state.value == SinkState.Done.Closed }
        assertEquals<Any>(held("platform", 1), logger.awaitFlushed(Duration.ZERO))

        stdout.release()
        assertEquals<Any>(Ok(Unit), logger.awaitClosed())
    }

    @Test
    fun `a removed sink is refused until Node has written its lines`() = holding { stdout ->
        val removed = logger.addOrFail(PlatformSink())
        log.i { "held" }
        assertEquals(written, logger.flush())
        logger.removeOrFail(removed.sink)
        eventually { removed.state.value == SinkState.Done.Closed }
        fun readd() = logger.configureHere { it.copy(sinks = listOf(ConfiguredSink(removed.sink))) }

        assertEquals<Any>(Err(ConfigError.StillInUse("platform")), readd())

        stdout.release()
        assertEquals<Any>(Ok(Unit), logger.awaitClosed())
        assertEquals<Any>(Ok(Unit), readd())
    }

    @Test
    fun `a warning Node could not write is no loss of a suspending sink either`() = holding(stdout = false) { stderr ->
        val installed = logger.addOrFail(throughPlatformSink("remote"))
        installed.lose(2)
        log.w { "after" }
        val flushed = async { logger.awaitFlushed() }
        eventually { warnings == listOf(2L) }

        stderr.fail("EPIPE")

        val lost = SinkError.Lost(3, SinkError.Dropped(WriteError.BrokenPipe(Stream.Err)))
        assertEquals<Any>(Err(FlushError.Lost(mapOf("remote" to lost), emptyMap())), flushed.await())
        assertEquals(3, installed.health.value.dropped)
        val _ = logger.awaitClosed()
        assertEquals(listOf(2L, 3L), warnings)
    }
}
