package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest

private data object BadRequest : ResultError

private val rejected: SinkError = SinkError.Rejected(BadRequest)

/** Entries a sink says it will never accept. */
class RejectedTest {
    private val reports = Reports()
    private val logger = testLogger(reports)
    private val log = logger.tag("app")

    // Longer than any test waits, so a backoff after a rejection shows as a test that fails.
    private val slowRetry = SinkFailure.Retry(1.minutes)

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    private fun rejectBad(entries: List<LogEntry>): SinkError? =
        rejected.takeIf { entries.any { entry -> entry.message.startsWith("bad") } }

    private fun rejectWarnings(entries: List<LogEntry>): SinkError? =
        rejected.takeIf { entries.any { entry -> entry.tag == INTERNAL_TAG } }

    private fun List<LogEntry>.ofTheApp(): List<String> = filter { it.tag != INTERNAL_TAG }.map { it.message }

    private fun List<LogEntry>.saidDropped(): Long =
        filter { it.tag == INTERNAL_TAG }.sumOf { it.fields["dropped"] as Long }

    /** That a flush says [count] entries were lost, the last to a rejection that named some. */
    private fun assertLostByName(count: Long, flushed: Result<Flushed, FlushError>) {
        val lost = assertIs<FlushError.Lost>(flushed.errorOrNull()).lost.getValue("server")
        assertEquals(count, lost.count)
        assertEquals(BadRequest, assertIs<SinkError.Rejected>(lost.lastError).error)
    }

    private fun lost(count: Long) = Err(FlushError.Lost(mapOf("server" to SinkError.Lost(count, rejected)), emptyMap()))

    @Test
    fun `under Retry a rejected entry is lost and those behind it go out at once`() = runTest {
        val sink = Recorder("server", slowRetry, failWith = { _, entry -> rejectBad(listOf(entry)) })
        val installed = logger.addOrFail(sink)

        listOf("good 1", "bad", "good 2", "good 3").forEach { log.i { it } }

        eventually { sink.entries.ofTheApp().size == 3 }
        assertEquals(listOf("good 1", "good 2", "good 3"), sink.entries.ofTheApp())
        assertEquals(1, installed.health.value.dropped)
        assertEquals(lost(1), logger.awaitFlushed())
        assertEquals(installed.closeFailed(SinkError.Lost(1, rejected)), logger.awaitClosed())
        assertEquals(1, sink.entries.saidDropped())
    }

    @Test
    fun `a sink that suspends goes on at once behind a rejected call of one entry`() = runTest {
        val remote = SendRecorder(
            "server",
            slowRetry,
            batch = 1,
            gather = Duration.ZERO,
            onSend = { _, entries -> rejectBad(entries) },
        )
        val installed = logger.addOrFail(remote.sink)

        listOf("good 1", "bad", "good 2", "good 3").forEach { log.i { it } }

        eventually { remote.landed.count { it.startsWith("good") } == 3 }
        assertEquals(1, remote.sentMessages.count { "bad" in it })
        assertEquals(lost(1), logger.awaitFlushed())
        assertEquals(installed.closeFailed(SinkError.Lost(1, rejected)), logger.awaitClosed())
    }

    @Test
    fun `a flush and a close that block count a rejected entry as lost and the rest as written`() {
        val sink = Recorder("server", slowRetry, failWith = { _, entry -> rejectBad(listOf(entry)) })
        val installed = logger.addOrFail(sink)

        listOf("good 1", "bad 1", "good 2").forEach { log.i { it } }
        assertEquals(lost(1), logger.flush())
        listOf("bad 2", "good 3").forEach { log.i { it } }
        assertEquals(installed.closeFailed(SinkError.Lost(2, rejected)), logger.close())

        assertEquals(listOf("good 1", "good 2", "good 3"), sink.entries.ofTheApp())
        assertEquals(2, sink.entries.saidDropped())
    }

    @Test
    fun `a rejection costs every entry of its call and none of the next`() = runTest {
        val remote = SendRecorder("server", slowRetry, batch = 3, onSend = { _, entries -> rejectBad(entries) })
        val installed = logger.addOrFail(remote.sink)

        listOf("good 1", "bad", "good 2", "good 3", "good 4", "good 5").forEach { log.i { it } }

        eventually { "good 5" in remote.landed }
        assertEquals(listOf("good 3", "good 4", "good 5"), remote.landed.filter { it.startsWith("good") })
        assertEquals(3, installed.health.value.dropped)
        assertEquals(installed.closeFailed(SinkError.Lost(3, rejected)), logger.awaitClosed())
    }

    /** Rejects the entries [isRefused] says and takes the others of the call. */
    private fun rejectOnly(entries: List<LogEntry>, isRefused: (LogEntry) -> Boolean): SinkError? =
        entries.filter(isRefused).takeIf { it.isNotEmpty() }?.let { SinkError.Rejected(BadRequest, it) }

    private val LogEntry.isBad: Boolean get() = message.startsWith("bad")

    @Test
    fun `a rejection that names its entries costs those and no other of its call`() = runTest {
        val remote = SendRecorder(
            "server",
            slowRetry,
            batch = 3,
            onSend = { _, entries -> rejectOnly(entries) { it.isBad } },
        )
        val installed = logger.addOrFail(remote.sink)

        listOf("good 1", "bad", "good 2", "good 3", "good 4", "good 5").forEach { log.i { it } }

        assertLostByName(1, logger.awaitFlushed())
        assertEquals(1, installed.health.value.dropped)
        val sentToServer = remote.sent.flatten().ofTheApp()
        assertEquals(listOf("good 1", "bad", "good 2", "good 3", "good 4", "good 5"), sentToServer)
        assertEquals(installed.closeFailed(SinkError.Lost(1, installed.health.value.lastError)), logger.awaitClosed())
        assertEquals(1, remote.sent.flatten().saidDropped())
    }

    @Test
    fun `a sink that suspends and names its refused entries gets none of that call again though a warning was in it`() =
        runTest {
            val remote = SendRecorder(
                "server",
                slowRetry,
                batch = 5,
                onSend = { _, entries -> rejectOnly(entries) { it.isBad } },
            )
            val installed = logger.addOrFail(remote.sink)
            installed.lose(3)

            listOf("good 1", "bad", "good 2").forEach { log.i { it } }
            assertLostByName(4, logger.awaitFlushed())

            assertEquals(listOf("good 1", "bad", "good 2"), remote.sent.flatten().ofTheApp())
            assertEquals(3, remote.sent.flatten().saidDropped())
            assertEquals(4, installed.health.value.dropped)

            // The fourth is still to be told of, which the close does.
            val _ = logger.awaitClosed()
            assertEquals(4, remote.sent.flatten().saidDropped())
        }

    @Test
    fun `a warning among the refused entries is counted for a later one and costs no entry`() = runTest {
        val takesWarnings = atomic(false)
        val sink = BatchRecorder(
            "server",
            slowRetry,
            failWith = { _, batch ->
                rejectOnly(batch) { it.isBad || it.tag == INTERNAL_TAG && !takesWarnings.value }
            },
        )
        val installed = logger.addOrFail(sink)
        installed.lose(3)

        log.i { "good" }
        assertLostByName(3, logger.awaitFlushed())
        assertEquals(0, sink.batches.flatten().saidDropped())
        assertEquals(3, installed.health.value.dropped)

        takesWarnings.value = true
        assertEquals(installed.closeFailed(SinkError.Lost(3, installed.health.value.lastError)), logger.awaitClosed())
        assertEquals(3, sink.batches.flatten().saidDropped())
    }

    @Test
    fun `a batching sink is told to give up the entries it named alone`() = runTest {
        val sink = BatchRecorder(
            "server",
            slowRetry,
            failWith = { _, batch -> rejectOnly(batch) { it.isBad } },
        )
        val _ = logger.addOrFail(sink)

        listOf("good 1", "bad", "good 2").forEach { log.i { it } }
        assertLostByName(1, logger.awaitFlushed())

        // The flush ends as the batch is settled, just before the sink is told.
        eventually { sink.givenUp.isNotEmpty() }
        assertEquals(listOf("bad"), sink.givenUp.flatten().ofTheApp())
    }

    @Test
    fun `a rejection that names an entry of no call or none at all loses nothing`() = runTest {
        val foreign = LogEntry(Instant.fromEpochSeconds(0), "app", LogLevel.INFO, "foreign")
        val named = listOf(emptyList(), listOf(foreign))
        val remote = SendRecorder(
            "server",
            slowRetry,
            batch = 1,
            onSend = { call, _ -> SinkError.Rejected(BadRequest, named[(call - 1) % 2]) },
        )
        val installed = logger.addOrFail(remote.sink)

        listOf("a", "b").forEach { log.i { it } }

        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        assertEquals(0, installed.health.value.dropped)
    }

    /** Names the bad entries of a call in a list that throws when read, as one over a cleared buffer does. */
    private fun rejectInCleared(entries: List<LogEntry>): SinkError? {
        val bad = entries.count { it.isBad }
        return if (bad == 0) null else SinkError.Rejected(BadRequest, Unreadable(bad))
    }

    private class Unreadable(override val size: Int) : AbstractList<LogEntry>() {
        override fun get(index: Int): LogEntry = error("the buffer was cleared")
    }

    @Test
    fun `a rejection whose list cannot be read costs its call and the sink goes on`() = runTest {
        val remote = SendRecorder("remote", slowRetry, batch = 5, onSend = { _, entries -> rejectInCleared(entries) })
        val batches = BatchRecorder("batches", slowRetry, failWith = { _, entries -> rejectInCleared(entries) })
        val plain = Recorder("plain", slowRetry, failWith = { _, entry -> rejectInCleared(listOf(entry)) })
        for (sink in listOf(remote.sink, batches, plain)) {
            val installed = logger.addOrFail(sink)
            // Leaves a warning, which goes out in the same call.
            installed.lose(2)
            log.i { "bad" }
            val _ = logger.awaitFlushed()
            log.i { "after" }

            val flushed = logger.awaitFlushed()
            assertEquals(3, assertIs<FlushError.Lost>(flushed.errorOrNull()).lost.getValue(sink.name).count)
            assertEquals(3, installed.health.value.dropped)
            logger.removeOrFail(sink)
        }
        assertEquals(1, remote.sent.flatten().count { it.message == "bad" })
        assertEquals(listOf("after"), remote.landed.filter { it == "after" })
    }

    @Test
    fun `a rejection whose list holds something else than entries costs no entry and the sink goes on`() = runTest {
        @Suppress("UNCHECKED_CAST")
        val named = listOf("bad") as List<LogEntry>
        val sink = BatchRecorder(failWith = { call, _ -> SinkError.Rejected(BadRequest, named).takeIf { call == 1 } })
        val installed = logger.addOrFail(sink)

        log.i { "first" }
        val _ = logger.awaitFlushed()
        log.i { "after" }

        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        assertEquals(listOf("after"), sink.batches.flatten().ofTheApp())
        assertEquals(0, installed.queued)
        assertEquals(0, installed.health.value.dropped)
    }

    @Test
    fun `a blocking flush returns though the list of a rejection cannot be read`() {
        val installed = logger.addOrFail(BatchRecorder(failWith = { _, entries -> rejectInCleared(entries) }))
        log.i { "bad" }

        val flushed = logger.flush()

        assertEquals(1, assertIs<FlushError.Lost>(flushed.errorOrNull()).lost.getValue("batches").count)
        assertEquals(1, installed.health.value.dropped)
    }

    @Test
    fun `health recovers with a call that took some of its entries`() = runTest {
        val remote = SendRecorder(
            "server",
            slowRetry,
            batch = 2,
            onSend = { _, entries -> rejectOnly(entries) { it.isBad } },
        )
        val installed = logger.addOrFail(remote.sink)

        listOf("good", "bad").forEach { log.i { it } }
        assertLostByName(1, logger.awaitFlushed())

        assertNull(installed.health.value.failingSince)
        assertEquals(1, installed.health.value.failures)
    }

    @Test
    fun `a rejection says how many entries it names and not what is in them`() {
        val secret = LogEntry(Instant.fromEpochSeconds(0), "app", LogLevel.INFO, "secret")

        assertEquals("Rejected(error=BadRequest)", "${SinkError.Rejected(BadRequest)}")
        assertEquals("Rejected(error=BadRequest, entries=1)", "${SinkError.Rejected(BadRequest, listOf(secret))}")
    }

    @Test
    fun `a rejected batch is given up to its sink and not handed over again`() = runTest {
        val sink = BatchRecorder("server", slowRetry, failWith = { _, batch -> rejectBad(batch) })
        val _ = logger.addOrFail(sink)

        log.i { "bad" }
        eventually { sink.givenUp.isNotEmpty() }
        log.i { "good" }
        eventually { sink.batches.flatten().ofTheApp() == listOf("good") }

        assertEquals(listOf(listOf("bad")), sink.givenUp.map { it.ofTheApp() })
        assertEquals(lost(1), logger.awaitFlushed())
    }

    @Test
    fun `an entry that first failed with Dropped is lost once its retry is rejected`() = runTest {
        val sink = Recorder(
            "server",
            SinkFailure.Retry(5.milliseconds),
            failWith = { attempt, entry ->
                if (entry.message != "bad") null else if (attempt < 3) refused else rejected
            },
        )
        val installed = logger.addOrFail(sink)

        log.i { "bad" }
        log.i { "good" }

        eventually { sink.entries.ofTheApp() == listOf("good") }
        val health = installed.health.value
        assertEquals(1, health.dropped)
        assertEquals(3, health.failures)
        assertEquals(rejected, health.lastError)
    }

    @Test
    fun `a rejection under Drop starts no pause`() = runTest {
        val sink = Recorder(
            "server",
            SinkFailure.Drop(backoff = 1.minutes),
            failWith = { _, entry -> rejectBad(listOf(entry)) },
        )
        val installed = logger.addOrFail(sink)

        listOf("bad", "good").forEach { log.i { it } }
        assertEquals(lost(1), logger.awaitFlushed())

        assertEquals(listOf("good"), sink.entries.ofTheApp())
        assertEquals(1, installed.health.value.dropped)
    }

    @Test
    fun `health shows a rejection as a failure until the next entry is written`() = runTest {
        val installed = logger.addOrFail(Recorder("server", failWith = { _, entry -> rejectBad(listOf(entry)) }))

        log.i { "bad" }
        val _ = logger.awaitFlushed()
        val failing = installed.health.value
        assertNotNull(failing.failingSince)
        assertEquals(rejected, failing.lastError)
        assertEquals(1, failing.failures)

        log.i { "good" }
        val _ = logger.awaitFlushed()
        assertNull(installed.health.value.failingSince)
        assertEquals(rejected, installed.health.value.lastError)
    }

    @Test
    fun `many rejected entries with written ones between them are one line on standard error`() = runTest {
        val sink = Recorder("server", slowRetry, failWith = { _, entry -> rejectBad(listOf(entry)) })
        val installed = logger.addOrFail(sink)

        repeat(50) {
            log.i { "bad $it" }
            log.i { "good $it" }
        }
        assertEquals(lost(50), logger.awaitFlushed())

        assertEquals(50, installed.health.value.dropped)
        assertEquals(listOf("kern.logger: sink \"server\" rejects entries: $rejected"), reports)
    }

    @Test
    fun `a sink that rejects entries still says so when it then fails for another reason`() = runTest {
        val sink = Recorder(
            "server",
            SinkFailure.Drop(Duration.ZERO),
            failWith = { _, entry -> rejectBad(listOf(entry)) ?: refused.takeIf { entry.message == "offline" } },
        )
        val _ = logger.addOrFail(sink)

        log.i { "bad" }
        log.i { "offline" }
        val _ = logger.awaitFlushed()

        val lines = listOf("rejects entries: $rejected", "failed: $refused")
        assertEquals(lines.map { "kern.logger: sink \"server\" $it" }, reports)
    }

    @Test
    fun `a sink that rejects the warning about dropped entries loses no entry by it`() = runTest {
        val takesWarnings = atomic(false)
        val sink = Recorder(
            "server",
            slowRetry,
            failWith = { _, entry ->
                rejectBad(listOf(entry)) ?: rejectWarnings(listOf(entry)).takeUnless { takesWarnings.value }
            },
        )
        val installed = logger.addOrFail(sink)

        log.i { "bad" }
        repeat(20) { log.i { "good $it" } }
        assertEquals(lost(1), logger.awaitFlushed())
        assertEquals(List(20) { "good $it" }, sink.entries.ofTheApp())
        assertEquals(0, sink.entries.saidDropped())

        assertEquals(installed.closeFailed(SinkError.Lost(1, rejected)), logger.awaitClosed())
        assertEquals(0, sink.entries.saidDropped())

        takesWarnings.value = true
        log.i { "opens it again" }
        assertEquals(installed.closeFailed(SinkError.Lost(1, rejected)), logger.awaitClosed())
        assertEquals(1, sink.entries.saidDropped())
        assertEquals(1, installed.health.value.dropped)
    }

    @Test
    fun `a sink that suspends and rejects the warning loses no entry by it`() = runTest {
        val remote = SendRecorder(
            "server",
            slowRetry,
            batch = 5,
            onSend = { _, entries -> rejectBad(entries) ?: rejectWarnings(entries) },
        )
        val installed = logger.addOrFail(remote.sink)
        log.i { "bad" }
        assertEquals(lost(1), logger.awaitFlushed())

        listOf("good 1", "good 2").forEach { log.i { it } }
        assertEquals(lost(1), logger.awaitFlushed())

        assertEquals(listOf("good 1", "good 2"), remote.landed)
        assertEquals(1, installed.health.value.dropped)

        // The warning is still owed, and the close tries it once more.
        val warnings = remote.sent.flatten().saidDropped()
        val _ = logger.awaitClosed()
        assertEquals(warnings + 1, remote.sent.flatten().saidDropped())
    }

    @Test
    fun `a batching sink that rejects the warning loses no entry by it and is told it will not come again`() = runTest {
        val sink = BatchRecorder(
            "server",
            slowRetry,
            failWith = { _, batch -> rejectBad(batch) ?: rejectWarnings(batch) },
        )
        val installed = logger.addOrFail(sink)
        log.i { "bad" }
        assertEquals(lost(1), logger.awaitFlushed())

        log.i { "good" }
        assertEquals(lost(1), logger.awaitFlushed())

        assertEquals(listOf("good"), sink.batches.flatten().map { it.message })
        assertEquals(1, installed.health.value.dropped)
        // The flush ends as the batch is settled, just before the sink is told.
        eventually { sink.givenUp.flatten().any { it.tag == INTERNAL_TAG } }
        assertEquals(listOf("bad"), sink.givenUp.flatten().ofTheApp())
        assertEquals(1, sink.givenUp.flatten().count { it.tag == INTERNAL_TAG })
    }

    @Test
    fun `a batch rejected with and without a warning costs its entries but not the count of the warning`() = runTest {
        val remote = SendRecorder("server", slowRetry, batch = 5, onSend = { _, entries -> rejectBad(entries) })
        val installed = logger.addOrFail(remote.sink)
        installed.lose(3)

        log.i { "bad" }
        assertEquals(lost(4), logger.awaitFlushed())
        assertEquals(4, installed.health.value.dropped)
        assertEquals(installed.closeFailed(SinkError.Lost(4, rejected)), logger.awaitClosed())

        assertEquals(listOf(2, 1), remote.sent.filter { call -> "bad" in call.ofTheApp() }.map { it.size })
        assertEquals(4, remote.sent.last().saidDropped())
    }

    @Test
    fun `a removed sink writes its whole queue though entries in it are rejected`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val remote = SendRecorder(
            "server",
            slowRetry,
            batch = 1,
            onSend = { _, entries ->
                gate.await()
                rejectBad(entries)
            },
        )
        val installed = logger.addOrFail(remote.sink)
        listOf("bad 1", "good 1", "bad 2", "good 2").forEach { log.i { it } }

        logger.removeOrFail(remote.sink)
        gate.complete(Unit)

        eventually { installed.isDone }
        assertEquals<SinkState>(SinkState.Done.Closed, installed.state.value)
        assertEquals(listOf("good 1", "good 2"), remote.landed.filter { it.startsWith("good") })
        assertEquals(2, installed.health.value.dropped)
        val told = "kern.logger: sink \"server\" was removed and closed: 2 entries lost in all"
        eventually { told in reports }
    }

    @Test
    fun `an entry a close gave up on and its sink then rejects counts once`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val remote = SendRecorder(
            "server",
            slowRetry,
            batch = 1,
            onSend = { call, _ -> if (call == 1) rejected.also { gate.await() } else null },
        )
        val installed = logger.addOrFail(remote.sink)
        log.i { "bad" }
        eventually { remote.sent.size == 1 }

        assertEquals(installed.closeFailed(SinkError.TimedOut(1)), logger.awaitClosed(50.milliseconds))
        gate.complete(Unit)
        eventually { installed.queued == 0 }

        assertEquals(1, installed.health.value.dropped)
        assertEquals(lost(1), logger.awaitFlushed())
        assertEquals(installed.closeFailed(SinkError.Lost(1, rejected)), logger.awaitClosed())
    }

    @Test
    fun `a close that returns Rejected is a failure of the sink and loses nothing`() {
        val sink = object : LogSink {
            override val name = "server"

            override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> = Ok(Unit)

            override fun close(): EmptyResult<SinkError> = Err(rejected)
        }
        val installed = logger.addOrFail(sink)
        log.i { "good" }

        assertEquals(installed.closeFailed(rejected), logger.close())

        val health = installed.health.value
        assertEquals(rejected, health.lastError)
        assertEquals(0, health.dropped)
        assertEquals(listOf("kern.logger: sink \"server\" failed: $rejected"), reports)
    }

    @Test
    fun `a warning that failed with Dropped and is then rejected is not sent again as it was`() = runTest {
        val calls = atomic(0)
        val sink = Recorder(
            "server",
            slowRetry,
            failWith = { _, entry ->
                if (entry.tag == INTERNAL_TAG) if (calls.incrementAndGet() == 1) refused else rejected else null
            },
        )
        val installed = logger.addOrFail(sink)
        installed.lose(2)

        assertEquals(installed.closeFailed(refused, SinkError.Lost(2, refused)), logger.awaitClosed())
        log.i { "good" }
        assertEquals(
            Err(FlushError.Lost(mapOf("server" to SinkError.Lost(2, rejected)), emptyMap())),
            logger.awaitFlushed(),
        )

        assertEquals(listOf("good"), sink.messages)
        assertEquals(2, installed.health.value.dropped)
        assertTrue(calls.value == 2, "${calls.value} warnings")
        assertFalse(installed.queued > 0)
    }

    /** A sink of each kind called server that calls [onCall] with the entries of each call, and what it took. */
    private fun ofEachKind(onCall: (List<LogEntry>) -> SinkError?): List<Pair<LogSink, () -> List<LogEntry>>> {
        val plain = Recorder("server", slowRetry, failWith = { _, entry -> onCall(listOf(entry)) })
        val batching = BatchRecorder("server", slowRetry, failWith = { _, batch -> onCall(batch) })
        val taken = atomic(emptyList<LogEntry>())
        val suspending = SuspendingSink("server", slowRetry, gather = 1.minutes) { entries, _ ->
            onCall(entries)?.let { return@SuspendingSink Err(it) }
            taken.value += entries
            Ok(Unit)
        }
        return listOf(
            plain to { plain.entries },
            batching to { batching.batches.flatten() },
            suspending to { taken.value },
        )
    }

    @Test
    fun `the first refused warning costs none of the entries sent with it`() = runTest {
        for ((val sink = first, val taken = second) in ofEachKind(::rejectWarnings)) {
            val logger = testLogger()
            val log = logger.tag("app")
            val installed = logger.addOrFail(sink)
            installed.lose(1)

            repeat(20) { log.i { "good $it" } }
            assertEquals(lost(1), logger.awaitFlushed())

            assertEquals(List(20) { "good $it" }, taken().ofTheApp())
            assertEquals(1, installed.health.value.dropped)
            assertEquals(1, installed.health.value.failures)
            assertEquals(0, taken().saidDropped())
            logger.removeAll()
        }
    }

    @Test
    fun `a warning rejected at a close is reported as any rejected call and is no error of the close`() = runTest {
        for ((val sink = first, val taken = second) in ofEachKind(::rejectWarnings)) {
            val reports = Reports()
            val logger = testLogger(reports)
            val installed = logger.addOrFail(sink)
            installed.lose(3)

            assertEquals(installed.closeFailed(SinkError.Lost(3, rejected)), logger.awaitClosed())

            assertEquals(1, installed.health.value.failures)
            assertEquals(rejected, installed.health.value.lastError)
            assertEquals(0, taken().saidDropped())
            val lines = listOf("lost 3 entries it had taken", "rejects entries: $rejected")
            assertEquals(lines.map { "kern.logger: sink \"server\" $it" }, reports)
            logger.removeAll()
        }
    }

    @Test
    fun `a close returns why it could not write the warning whatever the kind of the sink`() = runTest {
        for ((val sink = first) in ofEachKind { refused }) {
            val logger = testLogger()
            val installed = logger.addOrFail(sink)
            installed.lose(3)

            assertEquals(installed.closeFailed(refused, SinkError.Lost(3, refused)), logger.awaitClosed())

            assertEquals(1, installed.health.value.failures)
            logger.removeAll()
        }
    }

    @Test
    fun `a rejection is reported though a drop of the sink was reported before`() = runTest {
        val sink = Recorder("server", slowRetry, failWith = { _, entry -> rejectBad(listOf(entry)) })
        logger.addOrFail(sink).lose(1)

        repeat(20) { log.i { "bad $it" } }
        assertEquals(lost(21), logger.awaitFlushed())

        val lines = listOf("lost 1 entry it had taken", "rejects entries: $rejected")
        assertEquals(lines.map { "kern.logger: sink \"server\" $it" }, reports)
    }
}
