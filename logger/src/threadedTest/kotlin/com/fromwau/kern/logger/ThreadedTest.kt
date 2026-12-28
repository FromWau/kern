@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource
import kotlin.time.measureTime
import kotlin.time.measureTimedValue
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

/** Runs on real threads: each sink's worker, and Dispatchers.Default for the callers. */
class ThreadedTest {
    private val logger = testLogger()

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    /**
     * Installs a sink that runs [call] from inside its own write of the entry "trigger", plus an ordinary sink
     * named "other", logs the trigger, and returns what [call] returned, how long it took and the sink's handle.
     */
    private suspend fun <T> callFromInsideWrite(call: (InstalledSink) -> T): CalledInside<T> {
        val lock = reentrantLock()
        var outcome: CalledInside<T>? = null
        lateinit var self: InstalledSink
        val reentrant = Recorder(
            name = "reentrant",
            onWrite = { entry ->
                if (entry.message == "trigger") {
                    val start = TimeSource.Monotonic.markNow()
                    val result = call(self)
                    lock.withLock { outcome = CalledInside(result, start.elapsedNow(), self) }
                }
            },
        )
        self = logger.addOrFail(reentrant)
        val _ = logger.addOrFail(Recorder("other"))

        logger.tag("app").i { "trigger" }
        eventually(10.seconds) { lock.withLock { outcome != null } }
        return lock.withLock { outcome!! }
    }

    private data class CalledInside<T>(val result: T, val took: Duration, val self: InstalledSink)

    @Test
    fun `an entry queued when close gives up is dropped by it even when the worker wakes first`() = runTest {
        val woken = CompletableDeferred<Unit>()
        val writing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val sink = Recorder(
            name = "stuck",
            onFailure = SinkFailure.Retry(backoff = 10.seconds),
            failWith = { _, _ ->
                // The worker's first write once the close woke it, if it got anything to write, outlasts the close.
                if (woken.isCompleted && writing.complete(Unit)) {
                    val _ = runBlockingOrNull { withTimeoutOrNull(1.seconds) { release.await() } }
                }
                refused
            },
        )
        val installed = logger.addOrFail(sink)
        // Lets the woken worker take whatever is still queued before the close goes on.
        installed.afterAbandonWake = {
            woken.complete(Unit)
            val _ = runBlockingOrNull { withTimeoutOrNull(200.milliseconds) { writing.await() } }
        }
        try {
            logger.tag("app").i { "first" }
            eventually { installed.health.value.failingSince != null }
            logger.tag("app").i { "second" }

            val closed = logger.awaitClosed(300.milliseconds)

            assertEquals(installed.closeFailed(SinkError.TimedOut(pending = 2)), closed)
            assertEquals(2, installed.health.value.dropped)
        } finally {
            release.complete(Unit)
        }
    }

    @Test
    fun `a write that fails under Drop while a close that gave up counts its drop is counted once`() = runTest {
        val writing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val counted = CompletableDeferred<Unit>()
        val closeDone = CompletableDeferred<Unit>()
        val sink = Recorder(
            name = "dropping",
            onFailure = SinkFailure.Drop(backoff = 10.seconds),
            failWith = { _, _ ->
                writing.complete(Unit)
                val _ = runBlockingOrNull { withTimeoutOrNull(5.seconds) { release.await() } }
                refused
            },
        )
        val installed = logger.addOrFail(sink)
        // The write fails once the close gave up on the queue, and its drop waits between being counted and settled
        // until the close has counted what it dropped.
        installed.afterAbandonWake = {
            release.complete(Unit)
            val _ = runBlockingOrNull { withTimeoutOrNull(5.seconds) { counted.await() } }
        }
        installed.afterCloseDropCounted = {
            counted.complete(Unit)
            val _ = runBlockingOrNull { withTimeoutOrNull(5.seconds) { closeDone.await() } }
        }
        try {
            logger.tag("app").i { "one" }
            eventually { writing.isCompleted }

            val closed = logger.awaitClosed(300.milliseconds)

            assertEquals(installed.closeFailed(SinkError.TimedOut(pending = 1)), closed)
        } finally {
            closeDone.complete(Unit)
            release.complete(Unit)
        }
    }

    @Test
    fun `flush from inside a sink's write reports that sink at once and waits for the others`() = runTest {
        (val flushed = result, val took, val self) = callFromInsideWrite { logger.flush(5.seconds) }

        assertEquals(Ok(Flushed.StillQueued(mapOf(self.name to Pending.TimedOut(1)))), flushed)
        assertTrue(took < 2.seconds, "flush waited $took for the sink it was called from")
    }

    @Test
    fun `close from inside a sink's write reports that sink at once and closes the others`() = runTest {
        (val closed = result, val took, val self) = callFromInsideWrite { logger.close(5.seconds) }

        assertEquals(self.closeFailed(SinkError.TimedOut(1)), closed)
        assertTrue(took < 2.seconds, "close waited $took for the sink it was called from")
    }

    @Test
    fun `a sink closing itself from inside its write returns at once`() = runTest {
        (val closed = result, val took, val self) = callFromInsideWrite { self -> self.close(5.seconds) }

        assertEquals(self.closeFailed(SinkError.TimedOut(1)), closed)
        assertTrue(took < 2.seconds, "close waited $took")
    }

    @Test
    fun `a sink removing itself from inside its write returns at once and is removed`() = runTest {
        (val took) = callFromInsideWrite { self -> logger.removeOrFail(self.sink) }

        assertTrue(took < 2.seconds, "configure waited $took")
        assertEquals(listOf("other"), logger.sinks.value.map { it.sink.name })
    }

    @Test
    fun `a sink removing itself from inside its write is closed only after that write returns`() = runTest {
        lateinit var sink: Recorder
        val closesDuringWrite = atomic(-1)
        sink = Recorder(
            name = "self-removing",
            onWrite = {
                logger.removeOrFail(sink)
                closesDuringWrite.value = sink.closes
            },
        )
        val _ = logger.addOrFail(sink)

        logger.tag("app").i { "trigger" }

        eventually(10.seconds) { sink.closes == 1 }
        assertEquals(0, closesDuringWrite.value, "the sink was closed while its write was still running")
    }

    @Test
    fun `flush blocks until a slow sink has written everything queued before it`() {
        val slow = Recorder(onWrite = { val _ = runBlockingOrNull { delay(20.milliseconds) } })
        val _ = logger.addOrFail(slow)

        repeat(5) { logger.tag("app").i { "entry $it" } }

        assertEquals(Ok(Flushed.FullyWritten), logger.flush(5.seconds))
        assertEquals(5, slow.messages.size)
    }

    @Test
    fun `close during a hold replays the held entries before closing`() {
        val sink = Recorder()
        val _ = logger.addOrFail(sink)
        logger.holdUntilConfigured()

        logger.tag("boot").i { "held" }

        assertEquals(Ok(Unit), logger.close())
        assertEquals(listOf("held"), sink.messages)
        assertEquals(1, sink.closes)
    }

    @Test
    fun `close waits for the queue to drain before closing the sink`() {
        val order = mutableListOf<String>()
        val lock = reentrantLock()
        val slow = object : LogSink {
            override val name = "slow"

            override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> {
                val _ = runBlockingOrNull { delay(20.milliseconds) }
                lock.withLock { order += entry.message }
                return Ok(Unit)
            }

            override fun close(): EmptyResult<SinkError> {
                lock.withLock { order += "closed" }
                return Ok(Unit)
            }
        }
        val _ = logger.addOrFail(slow)

        repeat(3) { logger.tag("app").i { "entry $it" } }

        assertEquals(Ok(Unit), logger.close(5.seconds))
        assertEquals(listOf("entry 0", "entry 1", "entry 2", "closed"), lock.withLock { order.toList() })
    }

    @Test
    fun `close returns within its timeout even when a write starts after the queue drained`() = runTest {
        val firstStarted = Gate()
        val releaseFirst = Gate()
        val releaseHang = Gate()
        val sink = Recorder(
            onWrite = { entry ->
                when (entry.message) {
                    "first" -> {
                        firstStarted.open()
                        releaseFirst.await()
                    }
                    "hang" -> releaseHang.await()
                }
            },
        )
        val installed = logger.addOrFail(sink)
        logger.tag("app").i { "first" }

        withContext(Dispatchers.Default) {
            firstStarted.await()
            val closing = async { TimeSource.Monotonic.measureTimedValue { installed.close(1.seconds) } }
            delay(100.milliseconds)
            logger.tag("app").i { "hang" }
            releaseFirst.open()
            (val closed = value, val took = duration) = closing.await()
            releaseHang.open()

            assertTrue(took < 3.seconds, "close took $took")
            assertTrue(closed == Ok(Unit) || closed == installed.closeFailed(SinkError.TimedOut(0)), "$closed")
        }
        eventually { sink.closes == 1 }
    }

    @Test
    fun `during a hold a log call does not wait for another call's message to be built`() = runTest {
        val _ = logger.addOrFail(Recorder())
        logger.holdUntilConfigured()
        val building = Gate()
        val release = Gate()

        withContext(Dispatchers.Default) {
            val slow = launch {
                logger.tag("slow").i {
                    building.open()
                    release.await()
                    "slow"
                }
            }
            building.await()
            val took = TimeSource.Monotonic.measureTime { logger.tag("quick").i { "quick" } }
            release.open()
            slow.join()

            assertTrue(took < 1.seconds, "the quick call waited $took for the slow one's message")
        }
    }

    @Test
    fun `a sink removed while a retried write hangs is closed once the write returns`() = runTest {
        val started = Gate()
        val release = Gate()
        val sink = Recorder(
            onFailure = SinkFailure.Retry(backoff = 1.seconds),
            failWith = { _, _ -> refused },
            onWrite = {
                started.open()
                release.await()
            },
        )
        val _ = logger.addOrFail(sink)
        logger.tag("app").i { "stuck" }

        withContext(Dispatchers.Default) {
            started.await()
            logger.removeOrFail(sink)
            release.open()
        }

        eventually { sink.closes == 1 }
    }

    @Test
    fun `flush from inside a sink's write during a hold replays the held entries to that sink too`() = runTest {
        val heldLogged = Gate()
        val flushed = atomic(false)
        val inner = Recorder(
            name = "inner",
            onWrite = { entry ->
                if (entry.message == "trigger") {
                    heldLogged.await()
                    val _ = logger.flush(1.seconds)
                    flushed.value = true
                }
            },
        )
        val _ = logger.addOrFail(inner)
        val _ = logger.addOrFail(Recorder("other"))

        logger.tag("app").i { "trigger" }
        logger.holdUntilConfigured()
        logger.tag("app").i { "held" }
        heldLogged.open()
        eventually { flushed.value }
        val _ = logger.awaitFlushed()

        assertEquals(listOf("trigger", "held"), inner.messages)
    }

    @Test
    fun `no entry reaches a sink after it was removed and closed`() = runTest {
        val late = atomic(0)
        withContext(Dispatchers.Default) {
            val loggers = List(4) {
                launch {
                    while (isActive) {
                        logger.tag("app").i { "entry" }
                        // A runner has as many Default threads as loggers here: without it the body never resumes.
                        yield()
                    }
                }
            }
            repeat(300) {
                val closed = atomic(false)
                val sink = object : LogSink {
                    override val name = "churn"

                    override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> {
                        if (closed.value) late.incrementAndGet()
                        return Ok(Unit)
                    }

                    override fun close(): EmptyResult<SinkError> {
                        closed.value = true
                        return Ok(Unit)
                    }
                }
                val _ = logger.addOrFail(sink)
                logger.removeOrFail(sink)
            }
            delay(100.milliseconds)
            loggers.forEach { it.cancel() }
        }

        assertEquals(0, late.value, "entries written after the removed sink was closed")
    }

    @Test
    fun `many threads logging while sinks come and go lose nothing but what is counted as dropped`() = runTest {
        val threads = 8
        val perThread = 2_000
        val stable = Recorder("stable", capacity = 500)
        val installed = logger.addOrFail(stable)

        withContext(Dispatchers.Default) {
            val churn = launch {
                var round = 0
                while (isActive) {
                    // Room for every entry, so a starved churn sink never drops and the only loss is the stable one's.
                    val sink = Recorder("churn", capacity = threads * perThread)
                    val _ = logger.addOrFail(sink)
                    val level = if (round++ % 2 == 0) LogLevel.DEBUG else LogLevel.VERBOSE
                    logger.configureOrFail(stable) { it.copy(level = level) }
                    logger.removeOrFail(sink)
                }
            }
            List(threads) { thread ->
                launch {
                    repeat(perThread) { seq ->
                        logger.tag("t$thread").i("thread" to thread, "seq" to seq) { "entry" }
                    }
                }
            }.joinAll()
            churn.cancel()
        }
        val flushed = logger.awaitFlushed(10.seconds)

        val dropped = installed.health.value.dropped
        val lost = if (dropped == 0L) {
            Ok(Flushed.FullyWritten)
        } else {
            Err(FlushError.Lost(mapOf(installed.name to dropped), emptyMap()))
        }
        assertEquals(lost, flushed)
        val written = stable.entries.filter { it.tag != INTERNAL_TAG }
        assertEquals(threads * perThread.toLong(), written.size + dropped)
        written.groupBy { it.fields["thread"] }.forEach { (val thread = key, val entries = value) ->
            val seqs = entries.map { it.fields["seq"] as Int }
            assertEquals(seqs.sorted(), seqs, "thread $thread's entries arrived out of order")
        }
    }

    @Test
    fun `every entry logged while the sink list changes reaches exactly one of the old and new sinks`() = runTest {
        val threads = 4
        val perThread = 5_000
        // Room for every entry, so a sink that falls behind never drops one.
        fun round(index: Int) = Recorder("round $index", capacity = threads * perThread)
        val rounds = mutableListOf(round(0))
        val _ = logger.addOrFail(rounds.single())
        val swaps = MutableStateFlow(0)

        withContext(Dispatchers.Default) {
            val writers = List(threads) { thread ->
                launch {
                    var seen = 0
                    repeat(perThread) { seq ->
                        // Waits for the swapper now and then, so the list changes while every writer is logging.
                        if (seq > 0 && seq % (perThread / 20) == 0) seen = swaps.first { it > seen }
                        logger.tag("t$thread").i("thread" to thread, "seq" to seq) { "entry" }
                    }
                }
            }
            val swapper = launch {
                while (isActive) {
                    val next = round(rounds.size)
                    rounds += next
                    assertEquals(Ok(Unit), logger.configure { LoggerConfig(listOf(ConfiguredSink(next, allLevels))) })
                    swaps.update { it + 1 }
                    yield()
                }
            }
            writers.joinAll()
            swapper.cancel()
        }
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed(10.seconds))
        eventually(10.seconds) { rounds.dropLast(1).all { it.closes == 1 } }

        assertTrue(rounds.size > 10, "only ${rounds.size} rounds")
        repeat(threads) { thread ->
            val seqs = rounds.flatMap { round ->
                round.entries.filter { it.fields["thread"] == thread }.map { it.fields["seq"] as Int }
            }
            assertEquals(List(perThread) { it }, seqs, "thread $thread's entries, sink by sink")
        }
    }

    @Test
    fun `configure returns while a removed slow sink is still draining`() = runTest {
        val release = Gate()
        val slow = Recorder(name = "slow", onWrite = { release.await() })
        val _ = logger.addOrFail(slow)
        repeat(3) { logger.tag("app").i { "entry $it" } }

        val took = withContext(Dispatchers.Default) {
            TimeSource.Monotonic.measureTime { logger.removeOrFail(slow) }
        }
        assertEquals(0, slow.closes)
        release.open()

        assertTrue(took < 1.seconds, "configure waited $took")
        eventually { slow.closes == 1 }
        assertEquals(List(3) { "entry $it" }, slow.messages)
    }

    @Test
    fun `flush waits for a removed sink still draining`() = runTest {
        val slow = Recorder(name = "slow", onWrite = { val _ = runBlockingOrNull { delay(100.milliseconds) } })
        val _ = logger.addOrFail(slow)
        repeat(3) { logger.tag("app").i { "entry $it" } }
        logger.removeOrFail(slow)

        val flushed = withContext(Dispatchers.Default) { logger.flush(5.seconds) }

        assertEquals(Ok(Flushed.FullyWritten), flushed)
        assertEquals(List(3) { "entry $it" }, slow.messages)
    }

    @Test
    fun `flush running out of time reports a slow sink as still queued and loses nothing`() = runTest {
        val release = Gate()
        val slow = Recorder(name = "slow", onWrite = { release.await() })
        val installed = logger.addOrFail(slow)
        repeat(3) { logger.tag("app").i { "entry $it" } }

        val flushed = withContext(Dispatchers.Default) { logger.flush(100.milliseconds) }
        release.open()

        assertEquals(Ok(Flushed.StillQueued(mapOf(installed.name to Pending.TimedOut(3)))), flushed)
        assertEquals(Ok(Flushed.FullyWritten), withContext(Dispatchers.Default) { logger.flush(5.seconds) })
        assertEquals(List(3) { "entry $it" }, slow.messages)
        assertEquals(0, installed.health.value.dropped)
    }

    @Test
    fun `flush running out of time reports a removed sink still draining`() = runTest {
        val release = Gate()
        val slow = Recorder(name = "slow", onWrite = { release.await() })
        val installed = logger.addOrFail(slow)
        repeat(3) { logger.tag("app").i { "entry $it" } }
        logger.removeOrFail(slow)

        val flushed = withContext(Dispatchers.Default) { logger.flush(100.milliseconds) }
        release.open()

        assertEquals(Ok(Flushed.StillQueued(mapOf(installed.name to Pending.TimedOut(3)))), flushed)
    }

    @Test
    fun `close waits for a removed sink still draining and closes it once`() = runTest {
        val slow = Recorder(name = "slow", onWrite = { val _ = runBlockingOrNull { delay(100.milliseconds) } })
        val _ = logger.addOrFail(slow)
        repeat(3) { logger.tag("app").i { "entry $it" } }
        logger.removeOrFail(slow)

        val closed = withContext(Dispatchers.Default) { logger.close(5.seconds) }

        assertEquals(Ok(Unit), closed)
        assertEquals(List(3) { "entry $it" }, slow.messages)
        eventually { slow.closes == 1 }
        realDelay(100.milliseconds)
        assertEquals(1, slow.closes)
    }

    @Test
    fun `flush moves on past a sink whose retry fails and still waits for a healthy slow one`() = runTest {
        val failing = Recorder(
            name = "failing",
            onFailure = SinkFailure.Retry(backoff = 10.seconds),
            failWith = { _, _ -> refused },
        )
        val slow = Recorder(name = "slow", onWrite = { val _ = runBlockingOrNull { delay(100.milliseconds) } })
        val installedFailing = logger.addOrFail(failing)
        val _ = logger.addOrFail(slow)

        repeat(3) { logger.tag("app").i { "entry $it" } }
        eventually { installedFailing.health.value.failingSince != null }
        (val flushed = value, val took = duration) = withContext(Dispatchers.Default) {
            TimeSource.Monotonic.measureTimedValue { logger.flush(5.seconds) }
        }

        assertEquals(Ok(Flushed.StillQueued(mapOf(installedFailing.name to Pending.GaveUp(3, refused)))), flushed)
        assertEquals(3, slow.messages.size)
        assertEquals(2, failing.attempts, "the flush made the failing sink retry once at once")
        assertTrue(took < 2.seconds, "flush waited $took")
    }

    @Test
    fun `close running out of time drops what a slow sink still has queued`() = runTest {
        val release = CompletableDeferred<Unit>()
        val slow = Recorder(
            name = "slow",
            onWrite = {
                if (it.message == "entry 1") {
                    val _ = runBlockingOrNull { release.await() }
                }
            },
        )
        val installed = logger.addOrFail(slow)
        repeat(5) { logger.tag("app").i { "entry $it" } }
        eventually { slow.attempts == 2 }

        val closed = withContext(Dispatchers.Default) { installed.close(100.milliseconds) }

        val timedOut = closed.assertError<CloseError>().errors.getValue(installed.name).single() as SinkError.TimedOut
        assertEquals(4, timedOut.pending)
        release.complete(Unit)
        eventually { installed.queued == 0 && "entry 1" in slow.messages }
        // The logger's own entry about the drop may follow them.
        assertEquals(listOf("entry 0", "entry 1"), slow.messages.take(2))
        assertEquals(3L, installed.health.value.dropped, "all but the write still running")
    }

    @Test
    fun `close of a sink whose retry keeps failing drops exactly what it reports at its deadline`() = runTest {
        // Each round logs right before closing, so the close races the worker taking the entry.
        repeat(50) { round ->
            val sink = Recorder(
                name = "failing $round",
                onFailure = SinkFailure.Retry(backoff = 10.seconds),
                failWith = { _, _ -> refused },
            )
            val installed = logger.addOrFail(sink)
            logger.tag("app").i { "entry" }

            (val closed = value, val took = duration) = withContext(Dispatchers.Default) {
                TimeSource.Monotonic.measureTimedValue { installed.close(50.milliseconds) }
            }

            assertTrue(took < 1.seconds, "round $round: close took $took")
            assertEquals(installed.closeFailed(SinkError.TimedOut(1)), closed, "round $round")
            // A write still running at the deadline is dropped once it fails, after close returns.
            eventually { installed.health.value.dropped == 1L }
            assertEquals(0, installed.queued, "round $round")
            logger.removeOrFail(sink)
        }
    }

    @Test
    fun `health read while the worker counts what a full queue dropped includes that drop`() = runTest {
        val release = Gate()
        val sink = Recorder(
            capacity = 1,
            drop = DropPolicy.Newest,
            onWrite = { if (it.message == "first") release.await() },
        )
        val installed = logger.addOrFail(sink)
        logger.tag("app").i { "first" }
        eventually { sink.attempts == 1 }
        logger.tag("app").i { "queued" }
        logger.tag("app").i { "dropped" }
        val counting = Gate()
        val resume = Gate()
        installed.afterOverflowTaken = {
            counting.open()
            resume.await()
        }
        release.open()
        counting.await()

        val read = async(Dispatchers.Default) { installed.health.value.dropped }
        // A read that returns while the worker is still counting would report the drop as missing.
        val _ = withTimeoutOrNull(200.milliseconds) { read.await() }
        resume.open()

        assertEquals(1L, read.await())
    }

    @Test
    fun `a Retry write still running when close gives up is pending and dropped once it fails`() = runTest {
        val release = Gate()
        val sink = Recorder(
            name = "hanging",
            onFailure = SinkFailure.Retry(backoff = 10.seconds),
            failWith = { _, _ -> refused },
            onWrite = { release.await() },
        )
        val installed = logger.addOrFail(sink)
        logger.tag("app").i { "in flight" }
        eventually { sink.attempts == 1 }

        val closed = withContext(Dispatchers.Default) { installed.close(100.milliseconds) }
        release.open()

        assertEquals(installed.closeFailed(SinkError.TimedOut(1)), closed)
        eventually { installed.health.value.dropped == 1L }
        assertEquals(0, installed.queued)
        // The close the write held up runs once it fails, and tries the gap entry for the drop: one more attempt.
        eventually { sink.closes == 1 }
        val attempts = sink.attempts
        realDelay(50.milliseconds)
        assertEquals(attempts, sink.attempts, "the entry close gave up on was retried")
    }

    @Test
    fun `a Drop sink whose write fails while close waits loses that entry alone and close reports it`() = runTest {
        val started = Gate()
        val release = Gate()
        val sink = Recorder(
            name = "dropping",
            onFailure = SinkFailure.Drop(backoff = Duration.ZERO),
            failWith = { _, entry -> if (entry.message == "entry 0") refused else null },
            onWrite = { entry ->
                if (entry.message == "entry 0") {
                    started.open()
                    release.await()
                } else {
                    // Slow enough that the close sees the failure before the worker reaches the rest.
                    val _ = runBlockingOrNull { delay(50.milliseconds) }
                }
            },
        )
        val installed = logger.addOrFail(sink)
        repeat(4) { logger.tag("app").i { "entry $it" } }

        val closed = withContext(Dispatchers.Default) {
            started.await()
            val closing = async { installed.close(5.seconds) }
            delay(100.milliseconds)
            release.open()
            closing.await()
        }

        assertEquals(installed.closeFailed(SinkError.Lost(1)), closed)
        assertEquals(List(3) { "entry ${it + 1}" }, sink.entries.filter { it.tag != INTERNAL_TAG }.map { it.message })
        assertEquals(1L, installed.health.value.dropped)
        assertEquals(1, sink.closes)
    }

    @Test
    fun `a sink added back while it still drains keeps its handle and is never called twice at once`() = runTest {
        val started = Gate()
        val release = Gate()
        val sink = OverlapCountingSink(started, release)
        val first = logger.addOrFail(sink)
        repeat(3) { logger.tag("app").i { "entry $it" } }

        val second = withContext(Dispatchers.Default) {
            started.await()
            logger.removeOrFail(sink)
            val second = logger.addOrFail(sink)
            repeat(3) { logger.tag("app").i { "entry ${it + 3}" } }
            delay(100.milliseconds)
            release.open()
            second
        }
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed(5.seconds))
        realDelay(200.milliseconds)

        assertEquals(0, sink.overlaps, "calls into the sink overlapped")
        assertEquals(List(6) { "entry $it" }, sink.calls)
        assertSame(first, second)
        assertEquals(listOf(first), logger.sinks.value)
    }

    @Test
    fun `a sink removed during a blocked write is Draining until the write returns and then Closed`() = runTest {
        val release = Gate()
        val sink = Recorder(name = "blocked", onWrite = { release.await() })
        val installed = logger.addOrFail(sink)
        logger.tag("app").i { "blocked" }

        withContext(Dispatchers.Default) {
            eventually { sink.attempts == 1 }
            logger.removeOrFail(sink)
            assertEquals(SinkState.Draining, installed.state.value)
            assertEquals(0, sink.closes)

            release.open()
            eventually { installed.state.value == SinkState.Done.Closed }
        }

        assertEquals(1, sink.closes)
        assertEquals(listOf("blocked"), sink.messages)
    }

    @Test
    fun `a sink added back under a new name while it drains cannot share its old name with another`() = runTest {
        logger.retireTimeout.store(20.seconds)
        val gate = Gate()
        var says = "one"
        val renamed = object : LogSink by Recorder("one", onWrite = { gate.await() }) {
            override val name: String
                get() = says
        }
        val draining = logger.addOrFail(renamed)
        logger.tag("app").i { "entry" }
        logger.removeOrFail(renamed)
        says = "two"

        listOf("one", "two").forEach { name ->
            val both = listOf(ConfiguredSink(renamed, allLevels), ConfiguredSink(Recorder(name), allLevels))
            assertEquals(Err(ConfigError.NameTaken(name)), logger.configure { LoggerConfig(both) })
        }
        assertEquals(emptyList(), logger.sinks.value)
        assertEquals(SinkState.Draining, draining.state.value)

        assertSame(draining, logger.addOrFail(renamed))
        assertEquals("one", draining.name)
        gate.open()
    }

    @Test
    fun `a sink added back while it still drains takes the settings it is paired with now`() = runTest {
        val release = Gate()
        val sink = Recorder(name = "returning", onWrite = { entry -> if (entry.message == "slow") release.await() })
        val first = logger.addOrFail(sink)
        logger.tag("app").i { "slow" }

        val second = withContext(Dispatchers.Default) {
            eventually { sink.attempts == 1 }
            logger.removeOrFail(sink)
            val second = logger.addOrFail(sink, SinkConfig(LogLevel.WARN))
            logger.tag("app").i { "below the new level" }
            logger.tag("app").w { "written" }
            release.open()
            second
        }
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed(5.seconds))

        assertSame(first, second)
        assertEquals(SinkConfig(LogLevel.WARN), second.config.value)
        assertEquals(listOf("slow", "written"), sink.messages)
    }

    @Test
    fun `re-leveling several sinks in one configure applies to each entry all at once`() = runTest {
        val perThread = 20_000
        // Room for every entry, so none is dropped and each one missing went to neither sink.
        val left = Recorder("left", capacity = 4 * perThread)
        val right = Recorder("right", capacity = 4 * perThread)
        val debug = SinkConfig(LogLevel.DEBUG)
        val info = SinkConfig(LogLevel.INFO)
        val _ = logger.addOrFail(left, debug)
        val _ = logger.addOrFail(right, info)

        withContext(Dispatchers.Default) {
            val swapper = launch {
                var leftTakesDebug = true
                while (isActive) {
                    leftTakesDebug = !leftTakesDebug
                    val levels = if (leftTakesDebug) {
                        listOf(ConfiguredSink(left, debug), ConfiguredSink(right, info))
                    } else {
                        listOf(ConfiguredSink(left, info), ConfiguredSink(right, debug))
                    }
                    assertEquals(Ok(Unit), logger.configure { LoggerConfig(levels) })
                    yield()
                }
            }
            List(4) { thread ->
                launch {
                    repeat(perThread) { seq -> logger.tag("t$thread").d("seq" to seq) { "entry" } }
                }
            }.joinAll()
            swapper.cancel()
        }
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed(10.seconds))

        val received = (left.entries + right.entries).groupingBy { it.tag to it.fields["seq"] }.eachCount()
        assertEquals(4 * perThread, received.size, "entries that reached neither sink")
        assertEquals(emptyMap(), received.filterValues { it > 1 }, "entries that reached both sinks")
    }

    @Test
    fun `under sustained drops a sink gets at most one gap entry a second and every drop is counted`() = runTest {
        val sink = Recorder(
            name = "overrun",
            capacity = 1,
            onWrite = { val _ = runBlockingOrNull { delay(1.milliseconds) } },
        )
        val installed = logger.addOrFail(sink)

        withContext(Dispatchers.Default) {
            val until = TimeSource.Monotonic.markNow() + 2_500.milliseconds
            List(4) {
                launch {
                    while (until.hasNotPassedNow()) logger.tag("app").i { "entry" }
                }
            }.joinAll()
        }
        val flushed = logger.flush(5.seconds)

        fun gaps() = sink.entries.filter { it.tag == INTERNAL_TAG }
        fun gapCounts() = gaps().sumOf { it.fields["dropped"] as Long }
        val dropped = installed.health.value.dropped
        assertEquals(Err(FlushError.Lost(mapOf(installed.name to dropped), emptyMap())), flushed)
        assertTrue(dropped > 1_000, "only $dropped dropped")
        assertTrue(gaps().size in 1..4, "${gaps().size} gap entries")
        val apart = gaps().zipWithNext { earlier, later -> later.timestamp - earlier.timestamp }
        // The one-second spacing runs on the monotonic clock, while these timestamps come from the wall clock.
        assertTrue(apart.all { it >= 950.milliseconds }, "gap entries $apart apart")
        assertEquals(dropped, gapCounts() + installed.pendingGap)

        assertEquals(installed.closeFailed(SinkError.Lost(dropped)), logger.close())
        assertEquals(dropped, gapCounts())
    }

    @Test
    fun `a full queue under a burst makes flush report what it dropped though the queue drained`() = runTest {
        val release = Gate()
        val sink = Recorder(
            name = "burst",
            capacity = 2,
            onWrite = { entry -> if (entry.message == "first") release.await() },
        )
        val installed = logger.addOrFail(sink)
        logger.tag("app").i { "first" }
        eventually { sink.attempts == 1 }
        repeat(5) { logger.tag("app").i { "burst $it" } }
        release.open()

        val flushed = withContext(Dispatchers.Default) { logger.flush(5.seconds) }

        assertEquals(Err(FlushError.Lost(mapOf(installed.name to 3), emptyMap())), flushed)
        assertEquals(0, installed.queued)
        val messages = sink.entries
            .filter { it.tag != INTERNAL_TAG }
            .map { it.message }
        assertEquals(listOf("first", "burst 3", "burst 4"), messages)
        assertEquals(Ok(Flushed.FullyWritten), withContext(Dispatchers.Default) { logger.flush(5.seconds) })
    }

    /** A [BatchRecorder] busy with "first" until [release] opens, so what is logged meanwhile queues up behind it. */
    private suspend fun busyBatches(
        release: Gate,
        onFailure: SinkFailure = SinkFailure.Drop(),
        failWith: (call: Int, batch: List<LogEntry>) -> SinkError? = { _, _ -> null },
    ): BusySink {
        val sink = BatchRecorder(
            onFailure = onFailure,
            failWith = failWith,
            onBatch = { batch -> if (batch.any { it.message == "first" }) release.await() },
        )
        val installed = logger.addOrFail(sink)
        logger.tag("app").i { "first" }
        eventually { sink.calls == 1 }
        return BusySink(sink, installed)
    }

    private data class BusySink(val sink: BatchRecorder, val installed: InstalledSink)

    @Test
    fun `a batching sink gets what queued during a write in one call and a lone entry at once`() = runTest {
        val release = Gate()
        (val sink) = busyBatches(release)
        repeat(5) { logger.tag("app").i { "queued $it" } }
        release.open()
        assertEquals(Ok(Flushed.FullyWritten), withContext(Dispatchers.Default) { logger.flush(5.seconds) })

        logger.tag("app").i { "lone" }
        eventually { sink.batches.size == 3 }

        val messages = sink.batches.map { batch -> batch.map { it.message } }
        assertEquals(listOf(listOf("first"), List(5) { "queued $it" }, listOf("lone")), messages)
    }

    @Test
    fun `a sink that does not batch is called once per entry`() = runTest {
        val release = Gate()
        val sink = Recorder(onWrite = { if (it.message == "first") release.await() })
        val _ = logger.addOrFail(sink)
        logger.tag("app").i { "first" }
        eventually { sink.attempts == 1 }
        repeat(5) { logger.tag("app").i { "queued $it" } }
        release.open()

        assertEquals(Ok(Flushed.FullyWritten), withContext(Dispatchers.Default) { logger.flush(5.seconds) })
        assertEquals(6, sink.attempts)
    }

    @Test
    fun `a failed batch under Retry is retried whole and each entry is written once`() = runTest {
        val release = Gate()
        (val sink, val installed) = busyBatches(
            release,
            onFailure = SinkFailure.Retry(backoff = 10.milliseconds),
            failWith = { call, _ -> if (call == 2) refused else null },
        )
        repeat(5) { logger.tag("app").i { "queued $it" } }
        release.open()
        // A flush waiting while the batch fails would stop there; once it has failed, a flush retries it at once.
        eventually { installed.health.value.failures == 1L }

        assertEquals(Ok(Flushed.FullyWritten), withContext(Dispatchers.Default) { logger.awaitFlushed(5.seconds) })
        val messages = sink.batches.map { batch -> batch.map { it.message } }
        assertEquals(listOf(listOf("first"), List(5) { "queued $it" }), messages)
        assertEquals(3, sink.calls)
        assertEquals(1, installed.health.value.failures)
        assertEquals(0, installed.health.value.dropped)
    }

    @Test
    fun `a failed batch under Drop is dropped whole and counted per entry`() = runTest {
        val release = Gate()
        (val sink, val installed) = busyBatches(
            release,
            onFailure = SinkFailure.Drop(backoff = Duration.ZERO),
            failWith = { call, _ -> if (call == 2) refused else null },
        )
        repeat(5) { logger.tag("app").i { "queued $it" } }
        release.open()

        val flushed = withContext(Dispatchers.Default) { logger.flush(5.seconds) }
        logger.tag("app").i { "after" }
        eventually { sink.batches.size == 2 }

        assertEquals(Err(FlushError.Lost(mapOf(installed.name to 5L), emptyMap())), flushed)
        assertEquals(5, installed.health.value.dropped)
        assertEquals(1, installed.health.value.failures)
        val lastBatch = sink.batches.last()
        val gap = lastBatch[0]
        val after = lastBatch[1]
        assertEquals(mapOf("dropped" to 5L), gap.fields)
        assertEquals("after", after.message)
    }

    @Test
    fun `batching keeps each thread's entries in the order it logged them`() = runTest {
        val threads = 8
        val perThread = 2_000
        val sink = BatchRecorder(
            capacity = threads * perThread,
            onBatch = { val _ = runBlockingOrNull { delay(1.milliseconds) } },
        )
        val installed = logger.addOrFail(sink)

        withContext(Dispatchers.Default) {
            List(threads) { thread ->
                launch {
                    repeat(perThread) { seq -> logger.tag("t$thread").i("thread" to thread, "seq" to seq) { "entry" } }
                }
            }.joinAll()
        }
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed(30.seconds))

        val batches = sink.batches
        assertEquals(0, installed.health.value.dropped)
        assertEquals(threads * perThread, batches.sumOf { it.size })
        assertTrue(batches.any { it.size > 1 }, "no batch held more than one entry")
        assertTrue(batches.all { it.size <= 256 }, "a batch held ${batches.maxOf { it.size }} entries")
        batches.flatten().groupBy { it.fields["thread"] }.forEach { (val thread = key, val entries = value) ->
            assertEquals(List(perThread) { it }, entries.map { it.fields["seq"] }, "thread $thread")
        }
    }

    @Test
    fun `a flush never reports a sink whose writes keep failing as fully written wherever it starts`() = runTest {
        // Each case starts the flush at another point of the worker's take, attempt and backoff.
        for (batching in listOf(false, true)) {
            for (point in listOf("before the take", "during the attempt", "during the backoff")) {
                val inAttempt = Gate()
                val release = Gate()
                fun hold(entries: List<LogEntry>) {
                    if (point == "during the attempt" && entries.any { it.message == "entry 0" }) {
                        inAttempt.open()
                        release.await()
                    }
                }
                val name = "failing $batching $point"
                val retry = SinkFailure.Retry(10.milliseconds)
                val sink: LogSink = if (batching) {
                    BatchRecorder(name, retry, failWith = { _, _ -> refused }, onBatch = ::hold)
                } else {
                    Recorder(name, retry, failWith = { _, _ -> refused }, onWrite = { hold(listOf(it)) })
                }
                val installed = logger.addOrFail(sink)
                repeat(3) { logger.tag("app").i { "entry $it" } }
                when (point) {
                    "during the attempt" -> withContext(Dispatchers.Default) { inAttempt.await() }
                    "during the backoff" -> eventually { installed.health.value.failures >= 1 }
                }

                val flushed = withContext(Dispatchers.Default) {
                    val flushing = async { logger.flush(200.milliseconds) }
                    release.open()
                    flushing.await()
                }

                val pending = (flushed.assertSuccess() as? Flushed.StillQueued)?.pending?.get(installed.name)
                assertEquals(3, pending?.count, "$name: $flushed")
                assertEquals(3, installed.queued, name)
                logger.removeOrFail(sink)
            }
        }
    }

    @Test
    fun `a removed sink that gave up and the new sink that took its name are reported as one entry`() = runTest {
        val logger = testLogger(retireTimeout = 10.seconds)
        val old = Recorder(
            name = "file",
            onFailure = SinkFailure.Retry(backoff = 10.seconds),
            failWith = { _, _ -> refused },
        )
        val oldInstalled = logger.addOrFail(old)
        logger.tag("app").i { "for the old sink" }
        eventually { oldInstalled.health.value.failingSince != null }
        val release = Gate()
        val new = Recorder(name = "file", onWrite = { release.await() })
        logger.configure { LoggerConfig(listOf(ConfiguredSink(new, allLevels))) }.assertSuccess()
        repeat(2) { logger.tag("app").i { "for the new sink $it" } }

        val flushed = withContext(Dispatchers.Default) { logger.flush(300.milliseconds) }
        val closed = withContext(Dispatchers.Default) { logger.close(300.milliseconds) }
        val closedAgain = withContext(Dispatchers.Default) { logger.close(300.milliseconds) }
        release.open()
        logger.removeAll()

        assertEquals(Ok(Flushed.StillQueued(mapOf("file" to Pending.GaveUp(3, refused)))), flushed)
        assertEquals(Err(CloseError(mapOf("file" to listOf(SinkError.TimedOut(3))))), closed)
        val stillWriting = listOf(SinkError.TimedOut(1), refused, SinkError.Lost(2))
        assertEquals(Err(CloseError(mapOf("file" to stillWriting))), closedAgain)
    }

    /** A [testLogger] whose default sink, removed when it was made, has finished draining. */
    private suspend fun settledTestLogger(retireTimeout: Duration): Logger {
        val logger = testLogger(retireTimeout = retireTimeout)
        eventually { logger.draining.value.isEmpty() }
        return logger
    }

    /**
     * Installs a sink named "hung" on [logger] whose write blocks until the returned gate opens, logs three entries,
     * removes the sink while its first write blocks, and returns the gate and the sink's handle.
     */
    private suspend fun removeWhileHung(
        logger: Logger,
        sink: (onWrite: (LogEntry) -> Unit) -> Recorder = { onWrite -> Recorder(name = "hung", onWrite = onWrite) },
    ): HungSink {
        val started = Gate()
        val release = Gate()
        val installed = logger.addOrFail(
            sink { _ ->
                started.open()
                release.await(10.seconds)
            },
        )
        repeat(3) { logger.tag("app").i { "entry $it" } }
        withContext(Dispatchers.Default) { started.await() }
        logger.removeOrFail(installed.sink)
        return HungSink(release, installed)
    }

    private data class HungSink(val release: Gate, val installed: InstalledSink)

    @Test
    fun `a sink abandoned right after it wrote a line does not count that line as lost`() = runTest {
        val logger = testLogger(retireTimeout = 50.milliseconds)
        val release = Gate()
        val sink = Recorder()
        val installed = logger.addOrFail(sink)
        logger.failAt = { if (it == Logger.Step.WROTE) release.await() }
        logger.tag("app").i { "written" }
        eventually { sink.messages == listOf("written") }

        logger.removeOrFail(sink)
        eventually { installed.state.value == SinkState.Done.Abandoned }
        release.open()

        assertEquals(0, installed.health.value.dropped)
        assertEquals(0, installed.lostInAll)
        assertEquals(0, installed.queued)
    }

    @Test
    fun `a removed sink whose write hangs past the give-up is Abandoned and close reports its entries lost`() =
        runTest {
            val logger = testLogger(retireTimeout = 300.milliseconds)
            (val release, val installed) = removeWhileHung(logger)
            try {
                (val closed = value, val took = duration) =
                    withContext(Dispatchers.Default) { measureTimedValue { logger.close(5.seconds) } }
                val closedAgain = withContext(Dispatchers.Default) { logger.close(5.seconds) }

                val lost = Err(CloseError(mapOf("hung" to listOf(SinkError.Lost(3)))))
                assertEquals(lost, closed)
                assertEquals(lost, closedAgain)
                assertTrue(took < 2.seconds, "close waited $took for the hung sink")
                assertEquals(SinkState.Done.Abandoned, installed.state.value)
                assertEquals(3, installed.health.value.dropped)
                assertEquals(installed.closeFailed(SinkError.ClosedAlready, SinkError.Lost(3)), installed.close())
            } finally {
                release.open()
            }
        }

    @Test
    fun `a flush waiting on a removed sink whose write hangs stops waiting when it is abandoned`() = runTest {
        val logger = testLogger(retireTimeout = 300.milliseconds)
        (val release) = removeWhileHung(logger)
        try {
            (val flushed = value, val took = duration) =
                withContext(Dispatchers.Default) { measureTimedValue { logger.flush(5.seconds) } }

            assertEquals(Err(FlushError.Lost(mapOf("hung" to 3L), emptyMap())), flushed)
            assertTrue(took < 2.seconds, "flush waited $took for the hung sink")
        } finally {
            release.open()
        }
    }

    @Test
    fun `an abandoned sink whose write then returns is closed once and counts nothing again`() = runTest {
        val logger = testLogger(retireTimeout = 300.milliseconds)
        (val release, val installed) = removeWhileHung(logger)
        val sink = installed.sink as Recorder
        eventually { installed.state.value == SinkState.Done.Abandoned }
        assertEquals(0, sink.closes)

        release.open()
        eventually { sink.closes == 1 }
        realDelay(100.milliseconds)

        assertEquals(1, sink.closes)
        assertEquals(listOf("entry 0"), sink.messages)
        assertEquals(SinkState.Done.Abandoned, installed.state.value)
        assertEquals(SinkHealth(droppedBy = mapOf(DropCause.CLOSED to 3)), installed.health.value)
        assertEquals(0, installed.queued)
        assertEquals(Err(CloseError(mapOf("hung" to listOf(SinkError.Lost(3))))), logger.awaitClosed(5.seconds))
    }

    @Test
    fun `an abandoned sink whose write then fails counts nothing again and reports no failure`() = runTest {
        val reports = Reports()
        val logger = testLogger(reports, retireTimeout = 300.milliseconds)
        (val release, val installed) = removeWhileHung(logger) { onWrite ->
            Recorder(name = "hung", onWrite = onWrite, failWith = { _, _ -> refused })
        }
        val sink = installed.sink as Recorder
        eventually { installed.state.value == SinkState.Done.Abandoned }

        release.open()
        eventually { sink.closes == 1 }

        assertEquals(SinkHealth(droppedBy = mapOf(DropCause.CLOSED to 3)), installed.health.value)
        assertEquals(emptyList(), reports.filter { it.contains("failed") })
        assertEquals(Err(CloseError(mapOf("hung" to listOf(SinkError.Lost(3))))), logger.awaitClosed(5.seconds))
    }

    @Test
    fun `a sink added back after it was abandoned gets a new handle`() = runTest {
        val logger = testLogger(retireTimeout = 300.milliseconds)
        (val release, val first = installed) = removeWhileHung(logger)
        try {
            eventually { first.state.value == SinkState.Done.Abandoned }

            val second = logger.addOrFail(first.sink)

            assertTrue(first !== second, "the abandoned handle came back")
            assertEquals(SinkState.Active, second.state.value)
        } finally {
            release.open()
        }
    }

    @Test
    fun `a removed sink whose slow writes all return drains everything however long it takes`() = runTest {
        // Each write well inside the give-up, as a slow runner's sleeps overshoot, and all of them together past it.
        val logger = testLogger(retireTimeout = 500.milliseconds)
        val slow = Recorder(name = "slow", onWrite = { val _ = runBlockingOrNull { delay(100.milliseconds) } })
        val installed = logger.addOrFail(slow)
        repeat(10) { logger.tag("app").i { "entry $it" } }

        logger.removeOrFail(slow)
        eventually { installed.state.value != SinkState.Draining }

        assertEquals(SinkState.Done.Closed, installed.state.value)
        assertEquals(List(10) { "entry $it" }, slow.messages)
        assertEquals(SinkHealth(), installed.health.value)
    }

    @Test
    fun `a removed sink whose write starts late and hangs is abandoned once that write has hung for the give-up`() =
        runTest {
            val logger = testLogger(retireTimeout = 500.milliseconds)
            val slowStarted = Gate()
            val slowReturned = atomic<TimeSource.Monotonic.ValueTimeMark?>(null)
            val release = Gate()
            val sink = Recorder(
                name = "late",
                onWrite = { entry ->
                    if (entry.message.startsWith("slow")) {
                        slowStarted.open()
                        val _ = runBlockingOrNull { delay(300.milliseconds) }
                        // Before the hung write starts, so a pause of this thread only lengthens what is measured.
                        if (entry.message == "slow 1") slowReturned.value = TimeSource.Monotonic.markNow()
                    } else {
                        release.await(10.seconds)
                    }
                },
            )
            val installed = logger.addOrFail(sink)
            repeat(2) { logger.tag("app").i { "slow $it" } }
            logger.tag("app").i { "hung" }
            try {
                withContext(Dispatchers.Default) { slowStarted.await() }
                logger.removeOrFail(sink)
                withContext(Dispatchers.Default) {
                    withTimeoutOrNull(3.seconds) { while (slowReturned.value == null) delay(5.milliseconds) }
                }
                val slowEnd = assertNotNull(slowReturned.value, "the slow writes did not return")
                eventually { installed.state.value == SinkState.Done.Abandoned }
                val abandonedAfter = slowEnd.elapsedNow()

                assertTrue(abandonedAfter >= 500.milliseconds, "abandoned $abandonedAfter after the last slow write")
                assertEquals(List(2) { "slow $it" }, sink.messages)
                assertEquals(Err(CloseError(mapOf("late" to listOf(SinkError.Lost(1))))), logger.awaitClosed())
            } finally {
                release.open()
            }
        }

    @Test
    fun `a removed sink whose retry hangs after a backoff is abandoned once the retry has hung for the give-up`() =
        runTest {
            val logger = testLogger(retireTimeout = 500.milliseconds)
            val release = Gate()
            val attempts = atomic(0)
            val sink = Recorder(
                name = "retrying",
                onFailure = SinkFailure.Retry(backoff = 200.milliseconds),
                failWith = { attempt, _ -> refused.takeIf { attempt == 1 } },
                onWrite = { if (attempts.incrementAndGet() == 2) release.await(10.seconds) },
            )
            val installed = logger.addOrFail(sink)
            logger.tag("app").i { "hung" }
            try {
                eventually { installed.health.value.failures == 1L }
                logger.removeOrFail(sink)
                eventually { installed.state.value == SinkState.Done.Abandoned }

                assertEquals(1, installed.health.value.dropped)
                assertEquals(2, attempts.value)
            } finally {
                release.open()
            }
        }

    @Test
    fun `a sink added back while its abandoned write runs is not called again until that write returns`() =
        runTest {
            val logger = testLogger(retireTimeout = 300.milliseconds)
            val started = Gate()
            val release = Gate()
            val sink = OverlapCountingSink(started, release)
            val first = logger.addOrFail(sink)
            logger.tag("app").i { "entry 0" }
            withContext(Dispatchers.Default) { started.await() }
            logger.removeOrFail(sink)
            eventually { first.state.value == SinkState.Done.Abandoned }

            val second = logger.addOrFail(sink)
            repeat(2) { logger.tag("app").i { "entry ${it + 1}" } }
            realDelay(200.milliseconds)
            val beforeRelease = sink.calls
            release.open()
            val flushed = logger.awaitFlushed(5.seconds)

            assertTrue(first !== second, "the abandoned handle came back")
            assertEquals(listOf("entry 0"), beforeRelease)
            assertEquals(Err(FlushError.Lost(mapOf("returning" to 1L), emptyMap())), flushed)
            assertEquals(listOf("entry 0", "close", "entry 1", "entry 2"), sink.calls)
            assertEquals(0, sink.overlaps, "calls into the sink overlapped")
        }

    /**
     * Adds more sinks than Dispatchers.IO has threads, each blocking in its write until the returned gate opens,
     * then swaps them all for [healthy] and returns the gate and the stuck sinks' handles.
     */
    private suspend fun swapOutManyStuckSinks(logger: Logger, healthy: Recorder): StuckSinks {
        val release = Gate()
        val entered = atomic(0)
        val stuck = List(80) { index ->
            logger.addOrFail(
                Recorder(
                    name = "stuck $index",
                    onWrite = {
                        entered.incrementAndGet()
                        release.await(20.seconds)
                    },
                ),
            )
        }
        logger.tag("app").i { "stuck" }
        eventually(2.seconds) { entered.value == stuck.size }
        logger.replaceWith(healthy)
        return StuckSinks(release, stuck)
    }

    private data class StuckSinks(val release: Gate, val stuck: List<InstalledSink>)

    @Test
    fun `a configured sink writes every entry while more removed sinks than Dispatchers IO has threads hang`() =
        runTest {
            val logger = testLogger(retireTimeout = 300.milliseconds)
            val healthy = Recorder("healthy")
            (val release) = swapOutManyStuckSinks(logger, healthy)
            try {
                repeat(10) { logger.tag("app").i { "entry $it" } }
                withContext(Dispatchers.Default) {
                    withTimeoutOrNull(2.seconds) { while (healthy.messages.size < 10) delay(5.milliseconds) }
                }

                assertEquals(List(10) { "entry $it" }, healthy.messages)
            } finally {
                release.open()
            }
        }

    @Test
    fun `more removed sinks than Dispatchers IO has threads hanging in a write are each abandoned`() = runTest {
        val logger = testLogger(retireTimeout = 300.milliseconds)
        (val release, val stuck) = swapOutManyStuckSinks(logger, Recorder("healthy"))
        try {
            eventually(3.seconds) { logger.draining.value.isEmpty() }

            assertEquals(stuck.size, stuck.count { it.state.value == SinkState.Done.Abandoned })
        } finally {
            release.open()
        }
    }

    @Test
    fun `the app's own Dispatchers IO work runs while more sinks than it has threads hang in a write`() = runTest {
        val logger = testLogger(retireTimeout = 300.milliseconds)
        (val release) = swapOutManyStuckSinks(logger, Recorder("healthy"))
        try {
            val ran = withContext(Dispatchers.Default) {
                withTimeoutOrNull(1.seconds) { withContext(Dispatchers.IO) { true } }
            }

            assertEquals(true, ran, "a Dispatchers.IO task did not run within a second")
        } finally {
            release.open()
        }
    }

    @Test
    fun `draining lists removed sinks while a write blocks oldest removal first and drops each once Closed`() =
        runTest {
            val logger = settledTestLogger(retireTimeout = 10.seconds)
            (val releaseFirst = release, val first = installed) = removeWhileHung(logger)
            (val releaseSecond = release, val second = installed) =
                removeWhileHung(logger) { onWrite -> Recorder("second", onWrite = onWrite) }

            assertEquals(listOf(first, second), logger.draining.value)
            assertEquals(emptyList(), logger.sinks.value)

            releaseFirst.open()
            withContext(Dispatchers.Default) {
                withTimeout(5.seconds) { logger.draining.first { it == listOf(second) } }
            }
            assertEquals(SinkState.Done.Closed, first.state.value)

            releaseSecond.open()
            withContext(Dispatchers.Default) {
                withTimeout(5.seconds) { logger.draining.first { it.isEmpty() } }
            }
        }

    @Test
    fun `an abandoned sink is listed in abandoned until its stuck write returns and its close ran`() = runTest {
        val logger = settledTestLogger(retireTimeout = 300.milliseconds)
        (val release, val installed) = removeWhileHung(logger)
        try {
            withContext(Dispatchers.Default) {
                withTimeout(5.seconds) { logger.abandoned.first { it == listOf(installed) } }
            }
            // Listed as abandoned a moment before it leaves draining.
            eventually { logger.draining.value.isEmpty() }

            assertEquals(SinkState.Done.Abandoned, installed.state.value)
        } finally {
            release.open()
        }
        withContext(Dispatchers.Default) {
            withTimeout(5.seconds) { logger.abandoned.first { it.isEmpty() } }
        }

        assertEquals(1, (installed.sink as Recorder).closes)
        assertEquals(SinkState.Done.Abandoned, installed.state.value)
    }

    @Test
    fun `a removed sink whose write returns in time is never listed in abandoned`() = runTest {
        val logger = settledTestLogger(retireTimeout = 10.seconds)
        val seen = mutableListOf<List<InstalledSink>>()
        val lock = reentrantLock()
        backgroundScope.launch(Dispatchers.Default) { logger.abandoned.collect { lock.withLock { seen += it } } }
        (val release, val installed) = removeWhileHung(logger)

        release.open()
        eventually { installed.state.value == SinkState.Done.Closed }
        realDelay(50.milliseconds)

        assertEquals(listOf(emptyList()), lock.withLock { seen.toList() })
    }

    @Test
    fun `several abandoned sinks of one name are each listed in abandoned oldest first`() = runTest {
        val logger = settledTestLogger(retireTimeout = 300.milliseconds)
        (val releaseFirst = release, val first = installed) = removeWhileHung(logger)
        var releaseSecond: Gate? = null
        try {
            // Removed together, the two give-up timers can fire in either order, and the list is in abandonment order.
            withContext(Dispatchers.Default) {
                withTimeout(5.seconds) { logger.abandoned.first { it == listOf(first) } }
            }
            (val release, val second = installed) = removeWhileHung(logger)
            releaseSecond = release
            withContext(Dispatchers.Default) {
                withTimeout(5.seconds) { logger.abandoned.first { it.size == 2 } }
            }

            assertEquals(listOf(first, second), logger.abandoned.value)
        } finally {
            releaseFirst.open()
            releaseSecond?.open()
        }
    }

    @Test
    fun `a sink added back just as its removed handle closes keeps what that handle lost`() = runTest {
        val logger = settledTestLogger(retireTimeout = 10.seconds)
        val writeGate = Gate()
        val readdArmed = atomic(false)
        lateinit var old: InstalledSink
        val sink = object : LogSink {
            override val name = "returning"
            override val onFailure = SinkFailure.Drop(backoff = Duration.ZERO)
            override val drop = DropPolicy.LeastSevere

            // Read while configure holds the logger's lock: lets the removed handle close right then.
            override val capacity: Int
                get() {
                    if (readdArmed.value) {
                        writeGate.open()
                        val _ = runBlockingOrNull {
                            withTimeoutOrNull(5.seconds) { old.state.first { it == SinkState.Done.Closed } }
                        }
                    }
                    return 100
                }

            override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> {
                writeGate.await()
                return Err(refused)
            }
        }
        old = logger.addOrFail(sink)
        logger.tag("app").i { "lost" }
        eventually { old.queued == 1 }
        logger.removeOrFail(sink)

        readdArmed.value = true
        val second = withContext(Dispatchers.Default) { logger.addOrFail(sink) }
        readdArmed.value = false

        assertTrue(old !== second, "the closed handle came back")
        assertEquals(SinkState.Done.Closed, old.state.value)
        assertEquals(
            Err(CloseError(mapOf("returning" to listOf(refused, SinkError.Lost(1))))),
            withContext(Dispatchers.Default) { logger.close(5.seconds) },
        )
    }

    @Test
    fun `an abandoned sink leaves draining`() = runTest {
        val logger = settledTestLogger(retireTimeout = 300.milliseconds)
        (val release, val installed) = removeWhileHung(logger)
        try {
            assertEquals(listOf(installed), logger.draining.value)

            withContext(Dispatchers.Default) {
                withTimeout(5.seconds) { logger.draining.first { it.isEmpty() } }
            }
            assertEquals(SinkState.Done.Abandoned, installed.state.value)
        } finally {
            release.open()
        }
    }

    @Test
    fun `a sink added back while it drains leaves draining`() = runTest {
        val logger = settledTestLogger(retireTimeout = 10.seconds)
        (val release, val installed) = removeWhileHung(logger)
        try {
            assertEquals(listOf(installed), logger.draining.value)

            assertSame(installed, logger.addOrFail(installed.sink))

            assertEquals(emptyList(), logger.draining.value)
        } finally {
            release.open()
        }
    }

    /**
     * Records each call into it, write or close, and counts the calls that overlapped one another. Writing
     * "entry 0" opens [started] and blocks until [release] opens.
     */
    private class OverlapCountingSink(private val started: Gate, private val release: Gate) : LogSink {
        override val name = "returning"
        private val inside = atomic(0)
        private val overlapCount = atomic(0)
        private val lock = reentrantLock()
        private val recorded = mutableListOf<String>()

        val overlaps: Int
            get() = overlapCount.value

        /** Every call so far, in order: the message of each write, "close" for each close. */
        val calls: List<String>
            get() = lock.withLock { recorded.toList() }

        override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> = call(entry.message) {
            if (entry.message == "entry 0") {
                started.open()
                release.await(10.seconds)
            }
        }

        override fun close(): EmptyResult<SinkError> = call("close") {}

        private fun call(what: String, block: () -> Unit): EmptyResult<SinkError> {
            if (inside.incrementAndGet() > 1) overlapCount.incrementAndGet()
            lock.withLock { recorded += what }
            try {
                block()
            } finally {
                inside.decrementAndGet()
            }
            return Ok(Unit)
        }
    }

    @Test
    fun `an abandoned sink is told of its failed gap entry before it is closed`() = runTest {
        val logger = testLogger(retireTimeout = 100.milliseconds)
        val removed = atomic(false)
        val release = Gate()
        lateinit var sink: BatchRecorder
        val closesAtGivenUp = atomic(listOf<Int>())
        sink = BatchRecorder(
            onFailure = SinkFailure.Retry(backoff = 5.milliseconds),
            failWith = { _, _ -> refused },
            onBatch = { batch ->
                // The first write loses a line by itself, so the next carries a gap entry, and hangs until abandoned.
                if (batch.size == 1) reportDroppedBySink(1, Instant.DISTANT_PAST, Instant.DISTANT_PAST)
                if (batch.size == 2 && removed.value) release.await()
            },
            onGivenUp = { closesAtGivenUp.value += sink.closes },
        )
        val installed = logger.addOrFail(sink)
        logger.tag("app").i { "never written" }
        eventually { sink.calls >= 2 }

        removed.value = true
        logger.removeOrFail(sink)
        eventually(2.seconds) { installed.state.value == SinkState.Done.Abandoned }
        release.open()
        eventually { installed.callsReturned.isCompleted }

        assertEquals(INTERNAL_TAG, sink.givenUp.last().single().tag)
        assertEquals(listOf(0), closesAtGivenUp.value.distinct(), "given up after the sink was closed")
        assertEquals(1, sink.closes)
    }

    @Test
    fun `a close that timed out on a removed sink's last close does not close it again once it is Closed`() = runTest {
        val logger = testLogger(retireTimeout = 10.seconds)
        val closing = atomic(false)
        val release = Gate()
        val statesAtClose = atomic(listOf<SinkState>())
        lateinit var installed: InstalledSink
        val sink = object : LogSink {
            override val name = "slow close"

            override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> = Ok(Unit)

            override fun close(): EmptyResult<SinkError> {
                statesAtClose.value += installed.state.value
                if (installed.state.value == SinkState.Draining) {
                    closing.value = true
                    release.await()
                }
                return Ok(Unit)
            }
        }
        installed = logger.addOrFail(sink)
        logger.tag("app").i { "written" }
        eventually { installed.queued == 0 }

        logger.removeOrFail(sink)
        eventually { closing.value }
        val closed = withContext(Dispatchers.Default) { installed.close(50.milliseconds) }
        release.open()
        eventually { installed.callsReturned.isCompleted }

        assertEquals(Err(CloseError(mapOf("slow close" to listOf(SinkError.TimedOut(0))))), closed)
        assertEquals(listOf(SinkState.Draining), statesAtClose.value)
    }

    /** Blocks the calling thread until [installed] is [SinkState.Done.Closed], for at most five seconds. */
    private fun awaitClosedState(installed: InstalledSink) {
        val _ = runBlockingOrNull {
            withTimeoutOrNull(5.seconds) { installed.state.first { it == SinkState.Done.Closed } }
        }
    }

    @Test
    fun `a close that started while the sink was configured does not call it once its removal closed it`() = runTest {
        val logger = testLogger(retireTimeout = 10.seconds)
        lateinit var installed: InstalledSink
        val statesAtClose = atomic(listOf<SinkState>())
        val sink = object : LogSink {
            override val name = "closed meanwhile"

            override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> = Ok(Unit)

            override fun close(): EmptyResult<SinkError> {
                statesAtClose.value += installed.state.value
                return Ok(Unit)
            }
        }
        installed = logger.addOrFail(sink)
        logger.tag("app").i { "written" }
        eventually { installed.queued == 0 }
        val removed = atomic(false)
        installed.beforeCloseCall = {
            if (!removed.getAndSet(true)) {
                logger.removeOrFail(sink)
                awaitClosedState(installed)
            }
        }

        val closed = withContext(Dispatchers.Default) { installed.close(5.seconds) }

        assertEquals(SinkState.Done.Closed, installed.state.value)
        assertEquals(listOf(SinkState.Draining), statesAtClose.value)
        assertEquals(Ok(Unit), closed)
    }

    @Test
    fun `a removed sink becomes Closed only once no close of it is running`() = runTest {
        val logger = testLogger(retireTimeout = 10.seconds)
        lateinit var installed: InstalledSink
        val closes = atomic(0)
        val closedDuringACall = atomic(false)
        val workerClosed = Gate()
        val secondCloseStarted = Gate()
        val sink = object : LogSink {
            override val name = "closed twice"

            override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> = Ok(Unit)

            override fun close(): EmptyResult<SinkError> {
                if (closes.incrementAndGet() == 2) {
                    secondCloseStarted.open()
                    awaitClosedState(installed)
                }
                if (installed.state.value == SinkState.Done.Closed) closedDuringACall.value = true
                return Ok(Unit)
            }
        }
        installed = logger.addOrFail(sink)
        logger.tag("app").i { "written" }
        eventually { installed.queued == 0 }
        val removed = atomic(false)
        installed.beforeCloseCall = {
            if (!removed.getAndSet(true)) {
                logger.removeOrFail(sink)
                workerClosed.await()
            }
        }
        val ended = atomic(false)
        installed.afterRetiringClose = {
            if (!ended.getAndSet(true)) {
                workerClosed.open()
                secondCloseStarted.await()
            }
        }

        val _ = withContext(Dispatchers.Default) { installed.close(5.seconds) }
        secondCloseStarted.open()
        eventually { installed.callsReturned.isCompleted }

        assertFalse(closedDuringACall.value, "the sink was Closed while a close of it ran")
        assertEquals(1, closes.value)
    }

    @Test
    fun `a sink added back and removed again during its last close gives up its gap entry before it is Closed`() =
        runTest {
            val logger = testLogger(retireTimeout = 10.seconds)
            lateinit var installed: InstalledSink
            lateinit var sink: BatchRecorder
            val statesAtGapGivenUp = atomic(listOf<SinkState>())
            val readdOnClose = atomic(false)
            val removeAfterClose = atomic(false)
            sink = BatchRecorder(
                onFailure = SinkFailure.Drop(backoff = Duration.ZERO),
                failWith = { _, _ -> refused },
                onGivenUp = { entries ->
                    if (entries.single().tag == INTERNAL_TAG) statesAtGapGivenUp.value += installed.state.value
                },
                onClose = { if (readdOnClose.getAndSet(false)) assertSame(installed, logger.addOrFail(sink)) },
            )
            installed = logger.addOrFail(sink)
            logger.tag("app").i { "lost" }
            eventually { sink.givenUp.size == 1 }
            installed.afterRetiringClose = {
                if (removeAfterClose.getAndSet(false)) logger.removeOrFail(sink)
            }
            readdOnClose.value = true
            removeAfterClose.value = true

            logger.removeOrFail(sink)
            eventually { installed.callsReturned.isCompleted }

            assertEquals(SinkState.Done.Closed, installed.state.value)
            assertEquals(listOf(SinkState.Draining), statesAtGapGivenUp.value)
        }

    @Test
    fun `a sink added back as its removed handle gives up a failed gap entry reports each drop in one gap entry`() =
        runTest {
            val logger = testLogger(retireTimeout = 10.seconds)
            val handed = atomic(listOf<LogEntry>())
            val gapFailed = atomic(false)
            // Each gap entry handed counts as written: a sink that kept a gap line its write then failed on.
            val sink = BatchRecorder(
                onFailure = SinkFailure.Drop(backoff = Duration.ZERO),
                failWith = { _, batch ->
                    when {
                        batch.any { it.message == "lost" } -> refused
                        batch.first().tag == INTERNAL_TAG && !gapFailed.getAndSet(true) -> refused
                        else -> null
                    }
                },
                onBatch = { handed.value += it },
            )
            val installed = logger.addOrFail(sink)
            logger.tag("app").i { "lost" }
            eventually { sink.givenUp.size == 1 }
            val readded = atomic(false)
            installed.afterRetiringClose = {
                if (!readded.value) {
                    val _ = logger.addOrFail(sink)
                    readded.value = true
                }
            }

            logger.removeOrFail(sink)
            eventually { readded.value }
            logger.tag("app").i { "later" }
            logger.awaitFlushedWithReports()

            val gaps = handed.value.filter { it.tag == INTERNAL_TAG }
            assertEquals(1L, gaps.sumOf { it.fields["dropped"] as Long }, "gap entries handed: $gaps")
            assertTrue(handed.value.any { it.message == "later" })
        }

    @Test
    fun `a close a removed sink asked for during its last close does not close it again after it is added back`() =
        runTest {
            val logger = testLogger(retireTimeout = 10.seconds)
            lateinit var installed: InstalledSink
            val closes = atomic(0)
            val closesReturned = atomic(0)
            val closing = atomic(false)
            val release = Gate()
            val sink = object : LogSink {
                override val name = "closed once"

                override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> = Ok(Unit)

                override fun close(): EmptyResult<SinkError> {
                    closes.incrementAndGet()
                    if (installed.state.value == SinkState.Draining && !closing.getAndSet(true)) release.await()
                    closesReturned.incrementAndGet()
                    return Ok(Unit)
                }
            }
            installed = logger.addOrFail(sink)
            logger.tag("app").i { "written" }
            eventually { installed.queued == 0 }
            logger.removeOrFail(sink)
            eventually { closing.value }

            val _ = withContext(Dispatchers.Default) { installed.close(50.milliseconds) }
            assertSame(installed, logger.addOrFail(sink))
            release.open()
            eventually { closesReturned.value >= 1 }
            realDelay(300.milliseconds)

            assertEquals(1, closes.value)
        }
}
