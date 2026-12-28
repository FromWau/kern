package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

class SuspendingSinkTest {
    private val reports = Reports()
    private val logger = testLogger(reports)
    private val log = logger.tag("app")

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    @Test
    fun `entries logged within the gather time go out in one call`() = runTest {
        val remote = SendRecorder(gather = 1.minutes)
        val _ = logger.addOrFail(remote.sink)

        (1..3).forEach { log.i { "$it" } }
        val _ = logger.awaitFlushed()

        assertEquals(listOf(listOf("1", "2", "3")), remote.sentMessages)
    }

    @Test
    fun `an entry goes out by itself once the gather time is over`() = runTest {
        val remote = SendRecorder(gather = 50.milliseconds)
        val _ = logger.addOrFail(remote.sink)

        log.i { "alone" }

        eventually { remote.landed == listOf("alone") }
    }

    @Test
    fun `a full batch goes out before the gather time is over`() = runTest {
        val remote = SendRecorder(batch = 3)
        val installed = logger.addOrFail(remote.sink)

        (1..4).forEach { log.i { "$it" } }
        eventually { installed.queued == 1 }

        assertEquals(listOf(listOf("1", "2", "3")), remote.sentMessages)
    }

    @Test
    fun `a full queue goes out though it never fills a batch`() = runTest {
        val remote = SendRecorder(capacity = 2, batch = 5)
        val _ = logger.addOrFail(remote.sink)

        (1..2).forEach { log.i { "$it" } }

        eventually { remote.landed == listOf("1", "2") }
    }

    @Test
    fun `a flush sends at once and later entries gather again`() = runTest {
        val remote = SendRecorder(onSend = { _, _ -> null.also { delay(20.milliseconds) } })
        val _ = logger.addOrFail(remote.sink)

        (1..3).forEach { log.i { "$it" } }
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        assertEquals(listOf("1", "2", "3"), remote.landed)

        log.i { "4" }
        assertEquals(Ok(Unit), logger.awaitClosed())
        assertEquals(listOf("1", "2", "3", "4"), remote.landed)
    }

    @Test
    fun `a removed sink sends what it has at once`() = runTest {
        val remote = SendRecorder()
        val installed = logger.addOrFail(remote.sink)
        log.i { "last" }

        logger.removeOrFail(remote.sink)

        assertEquals<SinkState>(SinkState.Done.Closed, installed.state.first { it is SinkState.Done })
        assertEquals(listOf("last"), remote.landed)
    }

    @Test
    fun `a removed sink sends the warning about dropped entries still pending`() = runTest {
        val remote = SendRecorder(onSend = { call, _ -> refused.takeIf { call == 1 } })
        val installed = logger.addOrFail(remote.sink)
        log.i { "lost" }
        val _ = logger.awaitFlushed()

        logger.removeOrFail(remote.sink)

        assertEquals<SinkState>(SinkState.Done.Closed, installed.state.first { it is SinkState.Done })
        assertTrue(remote.landed.single().startsWith("dropped 1 entry"), "${remote.landed}")
    }

    @Test
    fun `a hung call is cancelled after the timeout and counts as failed`() = runTest {
        val wasCancelled = atomic(false)
        val remote = SendRecorder(
            timeout = 100.milliseconds,
            onSend = { call, _ ->
                if (call == 1) {
                    try {
                        awaitCancellation()
                    } finally {
                        wasCancelled.value = true
                    }
                }
                null
            },
        )
        val installed = logger.addOrFail(remote.sink)

        log.i { "hangs" }
        val lost = SinkError.Lost(1, SinkError.Dropped(SendTimedOut(100.milliseconds)))
        assertEquals(Err(FlushError.Lost(mapOf("remote" to lost), emptyMap())), logger.awaitFlushed())
        assertTrue(wasCancelled.value)
        assertEquals<SinkError?>(
            SinkError.Dropped(SendTimedOut(100.milliseconds)),
            installed.health.value.lastError,
        )
        log.i { "goes on" }
        val _ = logger.awaitFlushed()

        assertEquals("goes on", remote.landed.last())
    }

    @Test
    fun `a call that succeeds after its timeout is over counts as sent`() = runTest {
        val remote = SendRecorder(
            onFailure = SinkFailure.Retry(50.milliseconds),
            timeout = 50.milliseconds,
            onSend = { _, _ -> null.also { withContext(NonCancellable) { delay(150.milliseconds) } } },
        )
        val installed = logger.addOrFail(remote.sink)

        log.i { "entry" }

        assertEquals(Ok(Unit), logger.awaitClosed())
        assertEquals(listOf(listOf("entry")), remote.sentMessages)
        assertEquals(0, installed.health.value.failures)
    }

    @Test
    fun `a removed sink whose timeout is the longer one is not let go of before its call is cancelled`() = runTest {
        val logger = testLogger(retireTimeout = 100.milliseconds)
        val remote = SendRecorder(timeout = 500.milliseconds, onSend = { _, _ -> awaitCancellation() })
        val installed = logger.addOrFail(remote.sink)
        logger.tag("app").i { "hangs" }

        logger.removeOrFail(remote.sink)

        assertEquals<SinkState>(SinkState.Done.Closed, installed.state.first { it is SinkState.Done })
        assertEquals<SinkError?>(SinkError.Dropped(SendTimedOut(500.milliseconds)), installed.health.value.lastError)
    }

    @Test
    fun `a call that fails under Retry is sent again with the same entries`() = runTest {
        val remote = SendRecorder(
            onFailure = SinkFailure.Retry(50.milliseconds),
            onSend = { call, _ -> refused.takeIf { call == 1 } },
        )
        val _ = logger.addOrFail(remote.sink)

        (1..2).forEach { log.i { "$it" } }

        assertEquals(Ok(Unit), logger.awaitClosed())
        assertEquals(listOf("1", "2"), remote.landed)
        assertEquals(2, remote.sent.size)
        remote.sent.first().zip(remote.sent.last()).forEach { (val first, val second) -> assertSame(first, second) }
    }

    @Test
    fun `a throw costs the call and is reported with its stack trace`() = runTest {
        val other = Recorder("other")
        val remote = SendRecorder(onSend = { call, _ -> if (call == 1) error("no route") else null })
        val installed = logger.addOrFail(remote.sink)
        val _ = logger.addOrFail(other)

        log.i { "lost" }
        logger.awaitFlushedWithReports()

        val reason = assertIs<SinkError.Dropped>(installed.health.value.lastError).error
        assertEquals("no route", assertIs<Thrown>(reason).throwable.message)
        assertEquals(1, reports.count { "no route" in it }, "$reports")
        assertEquals("no route", other.entries.single { it.tag == INTERNAL_TAG }.throwable?.message)
    }

    @Test
    fun `an entry logged inside a call goes to the other sinks alone also after it suspended`() = runTest {
        val other = Recorder("other")
        val remote = SendRecorder(onSend = { _, _ ->
            log.i { "before" }
            delay(10.milliseconds)
            log.i { "after" }
            null
        })
        val _ = logger.addOrFail(remote.sink)
        val _ = logger.addOrFail(other)

        log.i { "entry" }
        logger.awaitFlushedWithReports()

        assertEquals(listOf(listOf("entry")), remote.sentMessages)
        assertEquals(setOf("entry", "before", "after"), other.messages.toSet())
    }

    @Test
    fun `an entry logged elsewhere while a call is suspended reaches the sink`() = runTest {
        val isSending = atomic(false)
        val goOn = atomic(false)
        val remote = SendRecorder(onSend = { call, _ ->
            isSending.value = true
            while (call == 1 && !goOn.value) delay(5.milliseconds)
            null
        })
        val installed = logger.addOrFail(remote.sink)
        log.i { "first" }
        // It would gather for a minute: a flush that does not wait has it sent now.
        val _ = logger.awaitFlushed(Duration.ZERO)
        eventually { isSending.value }

        log.i { "second" }
        assertEquals(2, installed.queued)
        goOn.value = true
        val _ = logger.awaitFlushed()

        assertEquals(listOf("first", "second"), remote.landed)
    }

    @Test
    fun `a flush from inside a call is refused and does not wait for that call`() = runTest {
        val results = atomic(emptyList<Any>())
        val remote = SendRecorder(onSend = { _, _ ->
            results.value += logger.awaitFlushed(5.seconds)
            null
        })
        val _ = logger.addOrFail(remote.sink)
        log.i { "entry" }

        val started = TimeSource.Monotonic.markNow()
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())

        assertTrue(started.elapsedNow() < 4.seconds)
        assertEquals(
            listOf<Any>(Err(FlushError.CalledFromSink("remote"))),
            results.value,
        )
    }

    @Test
    fun `no call gets more than a batch with the warning about dropped entries first`() = runTest {
        val remote = SendRecorder(batch = 2, onSend = { call, _ -> refused.takeIf { call == 1 } })
        val _ = logger.addOrFail(remote.sink)

        (1..2).forEach { log.i { "$it" } }
        val _ = logger.awaitFlushed()
        (3..4).forEach { log.i { "$it" } }
        val _ = logger.awaitFlushed()

        assertTrue(remote.sent.all { it.size <= 2 }, "${remote.sentMessages}")
        assertTrue(remote.landed.first().startsWith("dropped "), "${remote.landed}")
        assertTrue(remote.landed.takeLast(1) == listOf("4"), "${remote.landed}")
    }

    @Test
    fun `a close sends the warning about dropped entries still pending`() = runTest {
        val remote = SendRecorder(onSend = { call, _ -> refused.takeIf { call == 1 } })
        val _ = logger.addOrFail(remote.sink)
        log.i { "lost" }

        val lost = CloseError.Failed(mapOf("remote" to listOf(SinkError.Lost(1, refused))))
        assertEquals(Err(lost), logger.awaitClosed())

        assertTrue(remote.landed.single().startsWith("dropped 1 entry"), "${remote.landed}")
    }

    @Test
    fun `a transform changes what is sent and an entry it skips costs no call`() = runTest {
        val remote = SendRecorder()
        val _ = logger.configure {
            LoggerConfig(
                listOf(
                    ConfiguredSink(remote.sink, allLevels) { entry ->
                        entry.takeIf { it.message != "secret" }?.copy(message = "changed")
                    },
                ),
            )
        }

        log.i { "secret" }
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        assertEquals(emptyList(), remote.sentMessages)
        log.i { "shown" }

        assertEquals(Ok(Unit), logger.awaitClosed())
        assertEquals(listOf("changed"), remote.landed)
    }

    @Test
    fun `configure refuses a batch gather or timeout that makes no sense`() {
        val refusals = listOf(
            SendRecorder(batch = 0),
            SendRecorder(gather = (-1).milliseconds),
            SendRecorder(gather = Duration.INFINITE),
            SendRecorder(timeout = Duration.ZERO),
            SendRecorder(timeout = Duration.INFINITE),
        ).map { remote ->
            logger.configure { LoggerConfig(listOf(ConfiguredSink(remote.sink))) }.errorOrNull()
        }

        refusals.forEach { assertEquals("remote", assertIs<ConfigError.Invalid>(it).name) }
        assertEquals(emptyList(), logger.sinks.value)
    }

    /** A sink of an app's own around [inner], which it changes nothing of but its name. */
    private class Wrapping(inner: LogSink, override val name: String = "wrapping") : LogSink by inner

    @Test
    fun `configure refuses a wrapper that hides that its sink suspends`() {
        val kept = logger.addOrFail(Recorder("kept"))
        val sink = SendRecorder().sink

        for (wrapper in listOf(Wrapping(sink), Wrapping(Wrapping(sink, "inside")))) {
            val refused = logger.configure { it.copy(sinks = it.sinks + ConfiguredSink(wrapper)) }.errorOrNull()

            assertEquals("wrapping", assertIs<ConfigError.Invalid>(refused).name)
            assertEquals(listOf(kept), logger.sinks.value)
        }
    }

    @Test
    fun `a wrapper that suspends itself is given what its sink would be`() = runTest {
        val remote = SendRecorder()
        val wrapper = object : SuspendingSink by remote.sink as SuspendingSink {}
        val _ = logger.addOrFail(wrapper)

        (1..2).forEach { log.i { "$it" } }

        assertEquals(Ok(Unit), logger.awaitClosed())
        assertEquals(listOf(listOf("1", "2")), remote.sentMessages)
    }

    @Test
    fun `a wrapper around a sink that does not suspend writes through it`() = runTest {
        val plain = Recorder("plain")
        val batching = BatchRecorder("batching")
        val _ = logger.addOrFail(Wrapping(plain, "around plain"))
        val _ = logger.addOrFail(Wrapping(batching, "around batching"))

        (1..2).forEach { log.i { "$it" } }

        assertEquals(Ok(Unit), logger.awaitClosed())
        assertEquals(listOf("1", "2"), plain.messages)
        assertEquals(listOf("1", "2"), batching.batches.flatten().map { it.message })
        assertEquals(listOf(1, 1), listOf(plain.closes, batching.closes))
    }

    @Test
    fun `a write from outside a logger fails without a throw`() {
        val written = SendRecorder().sink.write(internalEntry(LogLevel.INFO, "entry"), SinkConfig())

        val _ = assertIs<SinkError.Dropped>(written.errorOrNull())
    }

    @Test
    fun `a gather time of zero sends each entry without a flush`() = runTest {
        val remote = SendRecorder(gather = Duration.ZERO)
        val _ = logger.addOrFail(remote.sink)

        log.i { "one" }

        eventually(1.minutes) { remote.landed == listOf("one") }
    }
}
