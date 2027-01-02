package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.becomesTrue
import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.getAndUpdate
import kotlinx.atomicfu.update
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.runTest

private val dropAtOnce = SinkFailure.Drop(Duration.ZERO)
private val retryLate = SinkFailure.Retry(never)

/** Holds back the tasks of a runner until [release]. */
private class HeldTasks {
    private val held = atomic<List<Runnable>?>(emptyList())

    fun dispatcher(): CoroutineDispatcher {
        val behind = sinkDispatcher()
        return object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                val before = held.getAndUpdate { it?.plus(block) }
                if (before == null) behind.dispatch(context, block)
            }
        }
    }

    fun release() {
        // Each block belongs to a dispatcher of its own.
        held.getAndSet(null)?.forEach { sinkDispatcher().dispatch(EmptyCoroutineContext, it) }
    }
}

/** One sink run for real: what is written, lost, retried and closed, and what its logger hears of it. */
class SinkRunnerTest {
    // Writing

    @Test
    fun `what is logged is written in order and a flush waits for it`() = runTest {
        val sink = Recorder()
        val test = RunnerUnderTest(sink)

        test.log("1", "2", "3")

        assertEquals(FlushEnd.Settled, test.flush())
        assertEquals(listOf("1", "2", "3"), sink.messages)
        assertEquals(SinkHealth(), test.health)
        assertEquals(0, test.runner.queued)
        assertNull(test.runner.busyFor)
    }

    @Test
    fun `a flush that blocks has everything written when it returns`() {
        val sink = BatchRecorder()
        val test = RunnerUnderTest(sink)
        test.log("1", "2", "3")

        assertEquals(FlushEnd.Settled, test.runner.flush(within(5.seconds))?.block())

        assertEquals(listOf("1", "2", "3"), sink.batches.flatten().shown)
    }

    @Test
    fun `a flush of an idle sink returns at once`() = runTest {
        assertEquals(FlushEnd.Settled, RunnerUnderTest(Recorder()).flush(Duration.ZERO))
    }

    @Test
    fun `everything of the sink runs inside it`() = runTest {
        val host = HostRecorder()
        val outside = atomic(0)
        fun look() {
            if (!host.isInside) outside.incrementAndGet()
        }
        val sink = BatchRecorder(
            onFailure = dropAtOnce,
            failWith = { call, _ -> if (call == 1) refused else null },
            onBatch = { look() },
            onGivenUp = { look() },
            onClose = { look() },
        )
        val test = RunnerUnderTest(sink, transform = { it.also { look() } }, host)

        test.log("1")
        val _ = test.close()

        assertEquals(listOf(1, 1), listOf(sink.givenUp.size, sink.closes))
        assertEquals(0, outside.value)
    }

    // Failures

    @Test
    fun `a write that throws loses its entry under Drop and is reported with the throw`() = runTest {
        val sink = Recorder(
            onFailure = dropAtOnce,
            onWrite = { if (it.message == "bad") error("broken") },
        )
        val test = RunnerUnderTest(sink)

        test.log("bad")
        assertEquals(FlushEnd.Settled, test.flush())

        val health = test.health
        assertEquals(mapOf(DropCause.FAILED to 1L), health.droppedBy)
        assertEquals(1, health.failures)
        assertNotNull(health.failingSince)
        assertIs<Thrown>(assertIs<SinkError.Dropped>(health.lastError).error)
        assertEquals(listOf("threw: broken"), test.host.events)

        test.log("good")
        assertEquals(FlushEnd.Settled, test.flush())
        assertEquals(listOf("warning of 1", "good"), sink.entries.shown)
        assertNull(test.health.failingSince)
        assertEquals(health.lastError, test.health.lastError)
    }

    @Test
    fun `under Drop nothing is written during the backoff`() = runTest {
        val sink = Recorder(onFailure = SinkFailure.Drop(never), failWith = { _, _ -> refused })
        val test = RunnerUnderTest(sink)
        test.log("1")
        val _ = test.flush()

        test.log("2", "3")
        assertEquals(FlushEnd.Settled, test.flush())

        assertEquals(1, sink.attempts)
        assertEquals(mapOf(DropCause.FAILED to 3L), test.health.droppedBy)
    }

    @Test
    fun `under Retry a failed entry is written again before those behind it`() = runTest {
        val sink = Recorder(
            onFailure = SinkFailure.Retry(1.milliseconds),
            failWith = { attempt, _ -> if (attempt <= 2) refused else null },
        )
        val test = RunnerUnderTest(sink)

        test.log("1", "2")

        eventually { sink.messages == listOf("1", "2") }
        assertEquals(4, sink.attempts)
        eventually { test.health.failingSince == null }
        assertEquals(0, test.health.dropped)
        assertEquals(2, test.health.failures)
    }

    @Test
    fun `a retry without a pause leaves others their turn`() = runTest {
        val isUp = atomic(false)
        val sink = Recorder(
            onFailure = SinkFailure.Retry(Duration.ZERO),
            failWith = { _, _ -> if (isUp.value) null else refused },
        )
        val test = RunnerUnderTest(sink)
        test.log("1")
        eventually { sink.attempts > 3 }

        isUp.value = true

        eventually { sink.messages == listOf("1") }
    }

    @Test
    fun `a flush under Retry ends with a failure and keeps the entries`() = runTest {
        val sink = Recorder(onFailure = retryLate, failWith = { _, _ -> refused })
        val test = RunnerUnderTest(sink)
        test.log("1", "2")
        eventually { sink.attempts == 1 && test.health.failures == 1L }

        assertEquals(FlushEnd.StillQueued(Pending.GaveUp(2, refused)), test.flush())

        assertEquals(2, sink.attempts)
        assertEquals(0, test.health.dropped)
    }

    @Test
    fun `a rejection that names entries loses those alone and starts no backoff`() = runTest {
        val sink = BatchRecorder(
            onFailure = SinkFailure.Drop(never),
            failWith = { _, batch ->
                val bad = batch.filter { it.message == "bad" }
                if (bad.isEmpty()) null else SinkError.Rejected(NotTaken, bad)
            },
        )
        val test = RunnerUnderTest(sink)
        test.log("good", "bad")
        val _ = test.flush()

        assertEquals(mapOf(DropCause.REJECTED to 1L), test.health.droppedBy)
        // Told once the call is over, which is a moment after the flush is.
        eventually { sink.givenUp.flatten().shown == listOf("bad") }
        test.log("next")
        val _ = test.flush()
        assertTrue("next" in sink.batches.flatten().shown)
        assertNull(test.health.failingSince)
    }

    @Test
    fun `a batch sink is told what it is not handed again`() = runTest {
        val sink = BatchRecorder(onFailure = dropAtOnce, failWith = { _, _ -> refused })
        val test = RunnerUnderTest(sink)
        test.log("1")
        val _ = test.close()

        assertEquals("1", sink.givenUp.flatten().shown.first())
    }

    private fun booksOf(
        queue: EntryQueue,
        tellsGivenUp: Boolean = false,
        batch: Int = 1,
        gather: Duration = Duration.ZERO,
        host: SinkHost = HostRecorder(),
        onFailure: SinkFailure = dropAtOnce,
    ) = SinkBooks(
        queue,
        onFailure,
        batch,
        tellsGivenUp,
        sends = false,
        gather,
        host,
        NoRoomMarks(IntArray(Severity.OFF + 1), IntArray(1), Severity.VERBOSE),
    )

    /** What is kept of an entry that a sink failed on, for whoever tells the sink. */
    private fun keptOfAFailedWrite(tellsGivenUp: Boolean): List<LogEntry> {
        val queue = EntryQueue(capacity = 10, DropPolicy.LeastSevere)
        val books = booksOf(queue, tellsGivenUp)
        val _ = queue.offer(testEntry("1"), behindOwn = false, mayWait = false)
        val write = assertIs<Todo.Write>(books.tell(Action.Ask))
        assertTrue(books.transformed(write.call, write.call.batch.entries, lost = emptyList()))

        assertEquals(Todo.Ask, books.tell(Action.Returned(write.call, Err(refused), spread = 0.0)))

        assertEquals(mapOf(DropCause.FAILED to 1L), books.healthNow.droppedBy)
        return books.takeGivenUp()
    }

    @Test
    fun `a lost entry is kept only for a sink that is told of it`() {
        assertEquals(listOf("1"), keptOfAFailedWrite(tellsGivenUp = true).shown)
        assertEquals(emptyList(), keptOfAFailedWrite(tellsGivenUp = false))
    }

    @Test
    fun `a batch whose worker died before it noted the answer of the sink has no number`() {
        val queue = EntryQueue(capacity = 10, DropPolicy.LeastSevere)
        val books = booksOf(queue)
        val _ = queue.offer(testEntry("1"))
        val write = assertIs<Todo.Write>(books.tell(Action.Ask))
        assertTrue(books.transformed(write.call, write.call.batch.entries, lost = emptyList()))

        val _ = books.endBrokenCall()

        assertNull(books.healthNow.droppedBy)
        assertNull(books.healthNow.dropped)
        assertTrue(books.healthNow.hadNoRoom)
    }

    @Test
    fun `a batch whose worker died in it and that is kept for a retry leaves the number until it is lost`() {
        val queue = EntryQueue(capacity = 10, DropPolicy.LeastSevere)
        val books = booksOf(queue, onFailure = retryLate)
        val _ = queue.offer(testEntry("1"))
        val write = assertIs<Todo.Write>(books.tell(Action.Ask))
        assertTrue(books.transformed(write.call, write.call.batch.entries, lost = emptyList()))

        val _ = books.endBrokenCall()
        assertEquals(emptyMap(), books.healthNow.droppedBy)
        assertFalse(books.healthNow.hadNoRoom)

        val _ = books.close(within(Duration.ZERO))
        assertNull(books.healthNow.droppedBy)
        assertTrue(books.healthNow.hadNoRoom)
    }

    @Test
    fun `a batch whose worker died in it has no number where the sink was let go of before that was noted`() {
        val queue = EntryQueue(capacity = 10, DropPolicy.LeastSevere)
        val books = booksOf(queue)
        val _ = queue.offer(testEntry("1"))
        val write = assertIs<Todo.Write>(books.tell(Action.Ask))
        assertTrue(books.transformed(write.call, write.call.batch.entries, lost = emptyList()))
        books.remove(within(Duration.ZERO))
        assertEquals(mapOf(DropCause.CLOSED to 1L), books.healthNow.droppedBy)

        val _ = books.endBrokenCall()

        assertNull(books.healthNow.droppedBy)
        assertTrue(books.healthNow.hadNoRoom)
    }

    @Test
    fun `a batch gathers its whole time though a close lost one that gathered before it`() = runTest {
        val queue = EntryQueue(capacity = 10, DropPolicy.LeastSevere)
        val books = booksOf(queue, batch = 10, gather = never)
        val _ = queue.offer(testEntry("1"))
        val first = assertIs<Todo.SleepUntil>(books.tell(Action.Ask)).mark
        val _ = books.close(within(Duration.ZERO))
        val close = assertIs<Todo.Close>(books.tell(Action.Ask)).call
        assertEquals(Todo.Ask, books.tell(Action.Returned(close, Ok(Unit), spread = 0.0)))
        // More than the clock of a browser rounds away.
        realDelay(5.milliseconds)
        val _ = queue.offer(testEntry("2"))

        val second = assertIs<Todo.SleepUntil>(books.tell(Action.Ask)).mark

        assertTrue(second > first, "the second batch gathers for what was left of the first")
        assertEquals(mapOf(DropCause.CLOSED to 1L), books.healthNow.droppedBy)
    }

    // Transform

    @Test
    fun `a transform changes and skips entries`() = runTest {
        val sink = Recorder()
        val test = RunnerUnderTest(
            sink,
            transform = {
                when (it.message) {
                    "skipped" -> null
                    "off" -> it.copy(level = LogLevel.OFF)
                    else -> it.copy(message = "${it.message}!")
                }
            },
        )

        test.log("1", "skipped", "off", "2")

        assertEquals(FlushEnd.Settled, test.flush())
        assertEquals(listOf("1!", "2!"), sink.messages)
        assertEquals(SinkHealth(), test.health)
    }

    @Test
    fun `an entry the transform throws on is lost and the throw reported once`() = runTest {
        val sink = Recorder()
        val test = RunnerUnderTest(sink, transform = { if (it.message == "good") it else error("no") })

        test.log("bad", "worse", "good")

        assertEquals(FlushEnd.Settled, test.flush())
        assertEquals(listOf("warning of 2", "good"), sink.entries.shown)
        assertEquals(mapOf(DropCause.OTHER to 2L), test.health.droppedBy)
        assertEquals(listOf("sink \"recorder\" drops entries its transform throws on: no"), test.host.events)
    }

    @Test
    fun `a retry does not ask the transform again`() = runTest {
        val asked = atomic(0)
        val sink = Recorder(
            onFailure = SinkFailure.Retry(1.milliseconds),
            failWith = { attempt, _ -> if (attempt == 1) refused else null },
        )
        val test = RunnerUnderTest(sink, transform = { it.also { asked.incrementAndGet() } })
        test.log("1")

        eventually { sink.messages == listOf("1") }
        assertEquals(1, asked.value)
    }

    @Test
    fun `a closed sink that skips all it gets is not closed again`() = runTest {
        val sink = Recorder()
        val test = RunnerUnderTest(sink, transform = { if (it.message == "skipped") null else it })
        test.log("1")
        assertEquals(Ok(Unit), test.close())

        test.log("skipped")
        assertEquals(Ok(Unit), test.close())

        assertEquals(1, sink.closes)
    }

    @Test
    fun `new settings and a new transform hold from the next write on`() = runTest {
        val seen = atomic<SinkConfig?>(null)
        val sink = LogSink("settings") { _, config ->
            seen.value = config
            Ok(Unit)
        }
        val test = RunnerUnderTest(sink, transform = { null })

        test.runner.configure(ConfiguredSink(sink, SinkConfig(LogLevel.WARN)))
        test.log("1")
        val _ = test.flush()

        assertEquals(SinkConfig(LogLevel.WARN), seen.value)
    }

    // A full queue

    /** What of 1 to 3 in a queue of two is left for a sink that is stuck in a backoff, and what is then logged. */
    private suspend fun leftBy(drop: DropPolicy): List<String> {
        val sink = Recorder(
            onFailure = retryLate,
            capacity = 2,
            drop = drop,
            failWith = { attempt, _ -> if (attempt == 1) refused else null },
        )
        val test = RunnerUnderTest(sink)
        test.log("in hand")
        eventually { test.health.failures == 1L }
        test.log("1", level = LogLevel.WARN)
        test.log("2")
        val waiting = test.runner.offer(testEntry("3"), mayWait = false)

        assertNull(waiting)
        assertEquals(mapOf(DropCause.QUEUE_FULL to 1L), test.health.droppedBy)
        assertTrue("lost: drops entries: its queue of 2 is full" in test.host.events)
        assertEquals(FlushEnd.Settled, test.flush())
        return sink.entries.shown
    }

    @Test
    fun `a full queue drops what its policy says`() = runTest {
        assertEquals(listOf("warning of 1", "in hand", "1", "3"), leftBy(DropPolicy.LeastSevere))
        assertEquals(listOf("warning of 1", "in hand", "2", "3"), leftBy(DropPolicy.Oldest))
        assertEquals(listOf("warning of 1", "in hand", "1", "2"), leftBy(DropPolicy.Newest))
        assertEquals(listOf("warning of 1", "in hand", "1", "3"), leftBy(DropPolicy.Wait(1.seconds)))
    }

    // Warnings

    @Test
    fun `a warning that did not go in is told again with what was lost since`() = runTest {
        val sink = BatchRecorder(onFailure = dropAtOnce, failWith = { call, _ -> if (call <= 2) refused else null })
        val test = RunnerUnderTest(sink)
        listOf("1", "2", "3").forEach {
            test.log(it)
            val _ = test.flush()
        }

        assertEquals(listOf(listOf("warning of 2", "3")), sink.batches.map { it.shown })
        assertEquals(2, test.health.dropped)
    }

    @Test
    fun `a warning comes once a second at most and a close writes one still pending`() = runTest {
        val sink = Recorder(onFailure = dropAtOnce, onWrite = { if (it.message == "bad") error("broken") })
        val test = RunnerUnderTest(sink)
        listOf("bad", "1", "bad", "2").forEach {
            test.log(it)
            val _ = test.flush()
        }
        assertEquals(listOf("warning of 1", "1", "2"), sink.entries.shown)

        assertEquals(Ok(Unit), test.close())

        assertEquals(listOf("warning of 1", "1", "2", "warning of 1"), sink.entries.shown)
        assertEquals(1, sink.closes)
    }

    @Test
    fun `a rejected warning costs no entry and goes alone from then on`() = runTest {
        val sink = BatchRecorder(
            onFailure = dropAtOnce,
            failWith = { call, batch ->
                when {
                    call == 1 -> refused
                    batch.first().warnsOf != null -> SinkError.Rejected(NotTaken)
                    else -> null
                }
            },
        )
        val test = RunnerUnderTest(sink)
        listOf("lost", "1").forEach {
            test.log(it)
            val _ = test.flush()
        }

        assertEquals(listOf(listOf("1")), sink.batches.map { it.shown })
        assertEquals(1, test.health.dropped)
        // Closed cleanly all the same.
        assertEquals(Ok(Unit), test.close())
        assertEquals(listOf("lost", "warning of 1", "warning of 1"), sink.givenUp.flatten().shown)
        assertEquals(2, test.host.events.count { it.startsWith("rejected") })
    }

    @Test
    fun `a log call without room is noted and told of in the next write`() = runTest {
        val sink = Recorder()
        val test = RunnerUnderTest(sink)
        raise(test.runner.noRoom, 0)

        assertEquals(SinkHealth(hadNoRoom = true), test.runner.healthNow)
        assertEquals(SinkHealth(hadNoRoom = true), test.health)
        test.log("1")
        val _ = test.flush()

        assertEquals(listOf("warning without a number", "1"), sink.entries.shown)
        // Back to an older number, as from a thread that was stopped between its read and its write.
        test.runner.noRoom[0] = 0
        assertEquals(Ok(Unit), test.close())
        assertEquals(listOf("warning without a number", "1", "warning without a number"), sink.entries.shown)
    }

    @Test
    fun `what the sink lost by itself is counted and told of`() = runTest {
        val sink = Recorder()
        val test = RunnerUnderTest(sink)

        test.runner.lostBySink(2, testTime, testTime)
        test.log("1")
        val _ = test.flush()

        assertEquals(listOf("warning of 2", "1"), sink.entries.shown)
        assertEquals(mapOf(DropCause.OTHER to 2L), test.health.droppedBy)
        assertEquals(listOf("lost: lost 2 entries it had taken"), test.host.events)
    }

    @Test
    fun `a line lost after its write counts and a warning lost so is told again`() = runTest {
        val sink = Recorder()
        val test = RunnerUnderTest(sink)
        raise(test.runner.noRoom, 0)
        test.log("1")
        val _ = test.flush()
        assertEquals(listOf("warning without a number", "1"), sink.entries.shown)

        sink.entries.forEach { test.runner.lostAfterWrite(it, refused) }
        assertEquals(mapOf(DropCause.FAILED to 1L), test.health.droppedBy)
        assertEquals(refused, test.health.lastError)
        assertEquals(Ok(Unit), test.close())

        assertEquals("warning of 1 or more", sink.entries.shown.last())
    }

    // Closing

    @Test
    fun `a close writes what is queued and closes once until the next write`() = runTest {
        val sink = Recorder()
        val test = RunnerUnderTest(sink)
        test.log("1", "2")

        assertEquals(Ok(Unit), test.close())
        assertEquals(listOf("1", "2"), sink.messages)
        assertEquals(Ok(Unit), test.close())
        assertEquals(1, sink.closes)

        test.log("3")
        assertEquals(Ok(Unit), test.close())
        assertEquals(listOf("1", "2", "3"), sink.messages)
        assertEquals(2, sink.closes)
        assertEquals(SinkState.Active, test.runner.state.value)
    }

    @Test
    fun `a close that blocks has the sink closed when it returns`() {
        val sink = Recorder()
        val test = RunnerUnderTest(sink)
        test.log("1", "2")

        assertEquals(Ok(Unit), test.runner.close(within(5.seconds))?.block())

        assertEquals(listOf("1", "2"), sink.messages)
        assertEquals(1, sink.closes)
    }

    /** A sink that takes everything and ends its every close with [onClose]. */
    private class Closing(private val onClose: () -> EmptyResult<SinkError>) : LogSink {
        override val name = "closing"
        val closes = atomic(0)

        override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> = Ok(Unit)

        override fun close(): EmptyResult<SinkError> {
            closes.incrementAndGet()
            return onClose()
        }
    }

    @Test
    fun `a failed close is a failure and its result is kept`() = runTest {
        val sink = Closing { Err(refused) }
        val test = RunnerUnderTest(sink)

        repeat(2) { assertEquals(Err(refused), test.close()) }

        assertEquals(1, sink.closes.value)
        assertEquals(1, test.health.failures)
        assertEquals(listOf("failed: $refused"), test.host.events)
    }

    @Test
    fun `a close that throws is a failure`() = runTest {
        val test = RunnerUnderTest(Closing { error("broken") })

        val error = assertIs<Err<SinkError>>(test.close()).error

        assertIs<Thrown>(assertIs<SinkError.Dropped>(error).error)
        assertEquals(listOf("threw: broken"), test.host.events)
    }

    @Test
    fun `what the close itself lost is told of and the sink closed again`() = runTest {
        val closes = atomic(0)
        var runner: SinkRunner? = null
        val sink = BatchRecorder(
            onClose = { if (closes.incrementAndGet() == 1) runner!!.lostBySink(1, testTime, testTime) },
        )
        val test = RunnerUnderTest(sink)
        runner = test.runner
        test.log("1")

        assertEquals(Ok(Unit), test.close())

        assertEquals(listOf("1", "warning of 1"), sink.batches.flatten().shown)
        assertEquals(2, sink.closes)
    }

    @Test
    fun `a sink that fails the warning about what its close lost is closed again all the same`() = runTest {
        val closes = atomic(0)
        var runner: SinkRunner? = null
        val sink = BatchRecorder(
            onFailure = dropAtOnce,
            failWith = { _, _ -> refused },
            onClose = { if (closes.incrementAndGet() == 1) runner!!.lostBySink(1, testTime, testTime) },
        )
        val test = RunnerUnderTest(sink)
        runner = test.runner

        assertEquals(Err(refused), test.close())

        assertEquals(2, sink.closes)
    }

    @Test
    fun `a close out of time loses what a failing sink holds and closes it`() = runTest {
        val sink = Recorder(onFailure = retryLate, failWith = { _, _ -> refused })
        val test = RunnerUnderTest(sink)
        test.log("1", "2")

        assertEquals(Err(SinkError.TimedOut(2)), test.close(moment))

        assertEquals(mapOf(DropCause.CLOSED to 2L), test.health.droppedBy)
        assertEquals(1, sink.closes)
        assertEquals(0, test.runner.queued)
    }

    @Test
    fun `a close without time begins no write of what is queued`() = runTest {
        val sink = Recorder(onFailure = retryLate, failWith = { attempt, _ -> if (attempt == 1) refused else null })
        val test = RunnerUnderTest(sink)
        test.log("1", "2")
        eventually { test.health.failures == 1L }

        assertEquals(Err(SinkError.TimedOut(2)), test.close(Duration.ZERO))

        assertEquals(listOf("warning of 2"), sink.entries.shown)
        assertEquals(1, sink.closes)
        // Lost before this one, which finds the sink closed.
        assertEquals(Ok(Unit), test.close())
    }

    // Removal

    @Test
    fun `a removed sink writes what it holds and closes for good`() = runTest {
        val sink = Recorder()
        val held = HeldTasks()
        val test = RunnerUnderTest(sink, dispatchers = held::dispatcher)
        test.log("1", "2")

        test.remove()
        test.log("late")
        held.release()

        eventually { test.runner.state.value == SinkState.Done.Closed }
        assertEquals(listOf("1", "2"), sink.entries.logged.shown)
        assertEquals(1, sink.closes)
        eventually { "ended" in test.host.events }
        assertEquals(listOf("lost: was removed and closed: 1 entry lost in all", "ended"), test.host.events)
        assertEquals(mapOf(DropCause.CLOSED to 1L), test.health.droppedBy)
        assertTrue(test.runner.isDead)
        assertEquals(FlushEnd.Settled, test.flush())
        assertEquals(Ok(Unit), test.close())
        assertEquals(1, sink.closes)
    }

    @Test
    fun `a close of a removed sink waits for the end of the removal and says how it went`() = runTest {
        val sink = Recorder(onFailure = retryLate, failWith = { _, _ -> refused })
        val test = RunnerUnderTest(sink)
        test.log("1")

        test.remove(moment)

        assertEquals(SinkState.Draining, test.runner.stateNow)
        assertEquals(Err(SinkError.TimedOut(1)), test.close())
        assertEquals(SinkState.Done.Closed, test.runner.stateNow)
        assertEquals(1, sink.closes)
    }

    @Test
    fun `a close of a removed sink is answered once the sink is closed for good`() {
        val books = booksOf(EntryQueue(capacity = 10, DropPolicy.LeastSevere))
        books.remove(within(never))
        val close = assertIs<Todo.Close>(books.tell(Action.Ask))
        val waiting = books.close(within(never)).wait

        assertEquals(Todo.Ask, books.tell(Action.Returned(close.call, Ok(Unit), spread = 0.0)))
        assertFalse(waiting.over.isCompleted)

        assertEquals(Todo.End, books.tell(Action.Ask))
        assertTrue(waiting.over.isCompleted)
        assertEquals(SinkState.Done.Closed, books.stateNow)
        assertEquals(Ok(Unit), books.end(waiting))
    }

    @Test
    fun `what a full queue dropped is told of once`() {
        val host = HostRecorder()
        val queue = EntryQueue(capacity = 1, DropPolicy.LeastSevere)
        val books = booksOf(queue, host = host)
        repeat(2) { val _ = queue.offer(testEntry("$it")) }

        val _ = books.tell(Action.Hurry)
        assertEquals(1, host.timesDropped)
        books.lostBySink(1, testTime, testTime)

        assertEquals(mapOf(DropCause.QUEUE_FULL to 1L, DropCause.OTHER to 1L), books.health.value.droppedBy)
        assertEquals(1, host.timesDropped)
    }

    @Test
    fun `the end of a sink is told of after what it lost though another tells of news meanwhile`() {
        val recorder = HostRecorder()
        var tellMeanwhile = {}
        val host = object : SinkHost by recorder {
            override fun lost(loss: LossReport) {
                // As another thread would, while this one is on its way to tell.
                tellMeanwhile().also { tellMeanwhile = {} }
                recorder.lost(loss)
            }
        }
        val books = booksOf(EntryQueue(capacity = 10, DropPolicy.LeastSevere), host = host)
        books.lostBySink(1, testTime, testTime)
        tellMeanwhile = { books.lostBySink(1, testTime, testTime) }

        books.remove(within(never))
        val close = assertIs<Todo.Close>(books.tell(Action.Ask))
        val _ = books.tell(Action.Returned(close.call, Ok(Unit), spread = 0.0))
        val _ = books.tell(Action.Ask)

        assertEquals("ended", recorder.events.last())
        assertEquals(1, recorder.events.count { it == "ended" })
    }

    @Test
    fun `news that there was no room to tell of is told of by whoever comes next`() {
        val recorder = HostRecorder()
        var isFull = true
        val host = object : SinkHost by recorder {
            override fun <T> stepping(step: () -> T): T = if (isFull) throw Error(NO_MEMORY) else step()
        }
        val books = booksOf(EntryQueue(capacity = 10, DropPolicy.LeastSevere), host = host)
        books.remove(within(never))

        val _ = assertFailsWith<Error> { books.announce() }
        assertEquals(SinkState.Active, books.state.value)
        isFull = false
        books.announce()

        assertEquals(SinkState.Draining, books.state.value)
    }

    @Test
    fun `a removal is told of in a task and not by the call that asks for it`() = runTest {
        val held = HeldTasks()
        val test = RunnerUnderTest(Recorder(), dispatchers = held::dispatcher)

        test.remove()

        assertEquals(SinkState.Active, test.runner.state.value)
        assertEquals(SinkState.Draining, test.runner.stateNow)
        held.release()
        eventually { test.runner.state.value == SinkState.Done.Closed }
    }

    @Test
    fun `nothing waits for the deadline of a removed sink once it is closed`() = runTest {
        val test = RunnerUnderTest(Recorder())
        test.log("one")

        test.remove(20.seconds)
        eventually { test.runner.isDead }

        assertTrue(becomesTrue(1.seconds) { !test.runner.isWaitedFor }, "its watch goes on")
    }

    @Test
    fun `a removed sink that goes on failing gives up in time and says so once`() = runTest {
        // Tried at 0, 400 and 800 ms of the removal, so that no write runs as its time ends, for which it is let go of.
        val sink = Recorder(onFailure = SinkFailure.Retry(400.milliseconds), failWith = { _, _ -> refused })
        val test = RunnerUnderTest(sink)
        test.log("1", "2", "3")
        eventually { sink.attempts == 1 }

        test.remove(1.seconds)

        eventually { "ended" in test.host.events }
        assertEquals(SinkState.Done.Closed, test.runner.state.value)
        assertEquals(mapOf(DropCause.CLOSED to 3L), test.health.droppedBy)
        assertEquals(1, sink.closes)
        assertTrue(sink.attempts >= 3, "${sink.attempts} attempts")
        val losses = test.host.events.filter { it.startsWith("lost") }
        assertEquals(listOf("lost: was removed and closed: 3 entries lost in all"), losses)
    }

    // The worker

    @Test
    fun `a worker that died in a call is replaced and the call counts as failed`() = runTest {
        val calls = atomic(0)
        // The third time is the transform of the second entry, and nothing around that catches this.
        val host = HostRecorder(onInside = { if (calls.incrementAndGet() == 3) throw IllegalStateException("died") })
        val sink = Recorder(onFailure = dropAtOnce)
        val test = RunnerUnderTest(sink, transform = { it }, host)
        test.log("1")
        val _ = test.flush()
        test.log("2")
        eventually { test.failures.isNotEmpty() }

        assertEquals(FlushEnd.Settled, test.flush())
        test.log("3")
        val _ = test.flush()

        assertEquals(listOf("1", "warning of 1", "3"), sink.entries.shown)
        assertEquals(mapOf(DropCause.FAILED to 1L), test.health.droppedBy)
    }

    /** Runs what is dispatched at once, but between [hold] and [release] only after that. */
    private class HeldDispatcher : CoroutineDispatcher() {
        private val behind = sinkDispatcher()
        private val held = atomic(emptyList<Runnable>())
        private val isHeld = atomic(false)

        fun hold() {
            isHeld.value = true
        }

        fun release() {
            isHeld.value = false
            held.getAndSet(emptyList()).forEach { behind.dispatch(EmptyCoroutineContext, it) }
        }

        override fun dispatch(context: CoroutineContext, block: Runnable) =
            if (isHeld.value) held.update { it + block } else behind.dispatch(context, block)
    }

    /** That [ask] alone gets an entry written whose wake failed as [fail] does. */
    private suspend fun assertWakes(fail: () -> Unit, ask: suspend RunnerUnderTest.() -> Unit) {
        val isFailing = atomic(false)
        val sink = Recorder()
        val test = RunnerUnderTest(sink, dispatchers = { FailingDispatcher({ isFailing.value }, fail) })
        test.log("1")
        assertEquals(FlushEnd.Settled, test.flush())
        realDelay(moment)
        isFailing.value = true
        test.log("2")
        isFailing.value = false
        // As long as a worker may take to wake.
        realDelay(1_100.milliseconds)
        assertEquals(listOf("1"), sink.messages)

        test.ask()

        assertEquals(listOf("1", "2"), sink.messages)
    }

    @Test
    fun `a flush alone wakes a worker whose wake was refused`() = runTest {
        assertWakes({ throw IllegalStateException("no room") }) { assertEquals(FlushEnd.Settled, flush()) }
    }

    @Test
    fun `a flush alone wakes a worker whose wake was lost`() = runTest {
        assertWakes({}) { assertEquals(FlushEnd.Settled, flush()) }
    }

    @Test
    fun `a close alone wakes a worker whose wake was refused`() = runTest {
        assertWakes({ throw IllegalStateException("no room") }) { assertEquals(Ok(Unit), close()) }
    }

    @Test
    fun `a close alone wakes a worker whose wake was lost`() = runTest {
        assertWakes({}) { assertEquals(Ok(Unit), close()) }
    }

    // Any other thread could end a call that the new worker has begun meanwhile.
    @Test
    fun `the call a worker died in is ended by the next worker itself`() = runTest {
        val dispatcher = HeldDispatcher()
        val calls = atomic(0)
        val host = HostRecorder(
            onInside = {
                if (calls.incrementAndGet() == 1) {
                    // The next worker is started at once, and gets no thread yet.
                    dispatcher.hold()
                    throw IllegalStateException("died")
                }
            },
        )
        val test = RunnerUnderTest(
            Recorder(onFailure = dropAtOnce),
            transform = { it },
            host,
            dispatchers = { dispatcher },
        )
        test.log("1")
        eventually { test.failures.isNotEmpty() }

        test.log("2")
        val flush = test.runner.flush(within(5.seconds))

        assertEquals(0, test.runner.healthNow.failures)
        dispatcher.release()
        assertEquals(FlushEnd.Settled, flush?.await())
        assertEquals(mapOf(DropCause.FAILED to 1L), test.health.droppedBy)
    }

    @Test
    fun `health says why no worker starts until one does`() = runTest {
        val refusals = atomic(2)
        val dispatchers = { FailingDispatcher({ refusals.getAndDecrement() > 0 }, { error("no thread") }) }
        val sink = Recorder()
        val test = RunnerUnderTest(sink, dispatchers = dispatchers)

        test.log("1")
        val health = test.health
        assertNotNull(health.failingSince)
        assertIs<Thrown>(assertIs<SinkError.Dropped>(health.lastError).error)
        assertEquals(1, test.runner.queued)

        test.log("2")
        test.log("3")
        eventually { sink.messages == listOf("1", "2", "3") }
        assertEquals(SinkHealth(), test.health)
    }

    @Test
    fun `a wake that nobody knows was lost is made good by a later log call`() = runTest {
        val isLost = atomic(true)
        val sink = Recorder(capacity = 1)
        val test = RunnerUnderTest(sink, dispatchers = { FailingDispatcher({ isLost.getAndUpdate { false } }, {}) })

        test.log("1")
        assertFalse(isLost.value)

        eventually {
            test.log("2")
            sink.messages.isNotEmpty()
        }
    }
}
