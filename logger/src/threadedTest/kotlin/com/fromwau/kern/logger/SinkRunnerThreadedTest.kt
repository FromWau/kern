package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.becomesTrue
import com.fromwau.kern.test.support.eventually
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** A sink that hangs on its own thread, and many threads that log, flush, close and remove at once. */
class SinkRunnerThreadedTest {
    private val entered = Gate()
    private val release = Gate()

    private fun hang() {
        entered.open()
        release.await()
    }

    /** Hangs in its first write. */
    private fun hangingWrites(capacity: Int = 10_000, drop: DropPolicy = DropPolicy.LeastSevere) =
        Recorder(capacity = capacity, drop = drop, onWrite = { if (!entered.isOpen) hang() })

    @Test
    fun `a flush of a sink that hangs ends at its time and tells what is queued`() = runBlocking {
        val sink = hangingWrites()
        val test = RunnerUnderTest(sink)
        test.log("1", "2")
        entered.await()
        val began = TimeSource.Monotonic.markNow()

        val blocked = test.runner.flush(within(moment))?.block()

        assertEquals(FlushEnd.StillQueued(Pending.TimedOut(2)), blocked)
        assertTrue(began.elapsedNow() >= moment)
        assertEquals(blocked, test.flush(moment))
        assertNotNull(test.runner.busyFor)
        release.open()
        assertEquals(FlushEnd.Settled, test.flush())
        assertEquals(listOf("1", "2"), sink.messages)
    }

    @Test
    fun `a close of a sink that hangs in a write ends in time and the sink is closed later`() = runBlocking {
        val sink = hangingWrites()
        val test = RunnerUnderTest(sink)
        test.log("1", "2", "3")
        entered.await()

        assertEquals(Err(SinkError.TimedOut(3)), test.runner.close(within(moment))?.block())

        assertEquals(0, sink.closes)
        assertEquals(mapOf(DropCause.CLOSED to 2L), test.health.droppedBy)
        assertEquals(listOf("lost: dropped 2 entries: a close ran out of time"), test.host.events)
        test.log("4")
        release.open()
        eventually { sink.entries.shown.lastOrNull() == "4" }
        assertEquals(listOf("1", "warning of 2", "4"), sink.entries.shown)
        assertEquals(1, sink.closes)
    }

    @Test
    fun `a close that hangs ends the call in time and closes that come meanwhile share it`() = runBlocking {
        val sink = BatchRecorder(onClose = ::hang)
        val test = RunnerUnderTest(sink)
        test.log("1")

        assertEquals(Err(SinkError.TimedOut(0)), test.close(moment))
        val late = async(Dispatchers.IO) { test.close() }
        assertFalse(becomesTrue(timeout = moment) { late.isCompleted })
        release.open()

        assertEquals(Ok(Unit), late.await())
        assertEquals(1, sink.closes)
    }

    @Test
    fun `a close that finds the sink closing with entries behind it writes them and closes again`() = runBlocking {
        val sink = BatchRecorder(onClose = { if (!entered.isOpen) hang() })
        val test = RunnerUnderTest(sink)
        val first = test.runner.close(within(5.seconds))
        entered.await()
        test.log("1")
        val second = test.runner.close(within(5.seconds))

        release.open()

        assertEquals(Ok(Unit), first?.await())
        assertEquals(Ok(Unit), second?.await())
        assertEquals(listOf("1"), sink.batches.flatten().shown)
        assertEquals(2, sink.closes)
    }

    @Test
    fun `a removed sink that hangs in a write is let go of and closed once that returns`() = runBlocking {
        val sink = BatchRecorder(onBatch = { if (!entered.isOpen) hang() })
        val test = RunnerUnderTest(sink)
        test.log("1")
        entered.await()
        test.log("2", "3")
        val waiting = test.runner.flush(within(5.seconds))

        test.remove(moment)

        eventually { "ended" in test.host.events }
        assertEquals(SinkState.Done.Abandoned, test.runner.state.value)
        assertEquals(mapOf(DropCause.CLOSED to 3L), test.health.droppedBy)
        assertEquals(FlushEnd.Settled, waiting?.await())
        assertEquals(0, test.runner.queued)
        // Neither may come while the sink is in its call.
        assertEquals(listOf(0, 0), listOf(sink.givenUp.size, sink.closes))

        release.open()

        eventually { sink.closes == 1 }
        assertEquals(listOf("1"), sink.givenUp.flatten().shown)
        assertEquals(listOf("1"), sink.batches.flatten().shown)
        assertEquals(
            listOf("lost: was let go of in a write that does not return: 3 entries lost", "ended"),
            test.host.events,
        )
    }

    @Test
    fun `a removed sink that hangs in its close is let go of`() = runBlocking {
        val sink = BatchRecorder(onClose = ::hang)
        val test = RunnerUnderTest(sink)
        test.log("1")

        test.remove(moment)

        eventually { "ended" in test.host.events }
        assertEquals(SinkState.Done.Abandoned, test.runner.state.value)
        assertEquals(0, test.health.dropped)
        release.open()
        assertEquals(1, sink.closes)
    }

    @Test
    fun `a transform that hangs is a call that hangs and nothing is written after it`() = runBlocking {
        val sink = Recorder()
        val test = RunnerUnderTest(sink, transform = { it.also { hang() } })
        test.log("1")
        entered.await()

        test.remove(moment)

        eventually { "ended" in test.host.events }
        assertEquals(
            "lost: was let go of in a transform that does not return: 1 entry lost",
            test.host.events.first(),
        )
        release.open()
        eventually { sink.closes == 1 }
        assertEquals(0, sink.attempts)
        assertEquals(mapOf(DropCause.CLOSED to 1L), test.health.droppedBy)
    }

    @Test
    fun `a log call waits for room and gets it`() = runBlocking {
        val sink = hangingWrites(capacity = 1, drop = DropPolicy.Wait(5.seconds))
        val test = RunnerUnderTest(sink)
        test.log("1")
        entered.await()
        test.log("2")
        val waiting = assertNotNull(test.runner.offer(testEntry("3")))

        release.open()
        test.runner.awaitRoom(waiting, TimeSource.Monotonic.markNow(), Sent(writer = null))

        assertEquals(FlushEnd.Settled, test.flush())
        assertEquals(listOf("1", "2", "3"), sink.messages)
        assertEquals(0, test.health.dropped)
    }

    @Test
    fun `a log call that waited its time drops an entry`() = runBlocking {
        val sink = hangingWrites(capacity = 1, drop = DropPolicy.Wait(moment))
        val test = RunnerUnderTest(sink)
        test.log("1")
        entered.await()
        test.log("2")
        val waiting = assertNotNull(test.runner.offer(testEntry("3")))

        test.runner.awaitRoom(waiting, TimeSource.Monotonic.markNow(), Sent(writer = null))

        assertEquals(mapOf(DropCause.QUEUE_FULL to 1L), test.health.droppedBy)
        release.open()
        assertEquals(FlushEnd.Settled, test.flush())
        assertEquals(listOf("1", "warning of 1", "3"), sink.entries.shown)
    }

    @Test
    fun `a log call in line for room is let go of with the sink`() = runBlocking {
        val sink = hangingWrites(capacity = 1, drop = DropPolicy.Wait(60.seconds))
        val test = RunnerUnderTest(sink)
        test.log("1")
        entered.await()
        test.log("2")
        val waiting = assertNotNull(test.runner.offer(testEntry("3")))

        test.remove(moment)
        test.runner.awaitRoom(waiting, TimeSource.Monotonic.markNow(), Sent(writer = null))

        assertEquals(mapOf(DropCause.CLOSED to 3L), test.health.droppedBy)
        assertEquals(0, test.runner.queued)
        release.open()
    }

    @Test
    fun `every entry of many threads is written or counted while others flush and close`() = runBlocking {
        val sink = BatchRecorder(capacity = 50)
        val test = RunnerUnderTest(sink)
        val threads = 4
        val each = 2_000

        val loggers = List(threads) { thread ->
            launch(Dispatchers.IO) { repeat(each) { test.log("$thread-$it") } }
        }
        val others = List(2) {
            async(Dispatchers.IO) {
                List<EmptyResult<SinkError>>(20) {
                    val _ = test.flush()
                    test.close()
                }
            }
        }
        loggers.joinAll()
        val _ = others.awaitAll()
        assertEquals(Ok(Unit), test.close())

        val written = sink.batches.flatten().logged
        assertEquals((threads * each).toLong(), written.size + test.health.dropped)
        val told = sink.batches.flatten().sumOf { it.warnsOf ?: 0 }
        assertEquals(test.health.dropped, told)
        repeat(threads) { thread ->
            val order = written.map { it.message.split("-") }.filter { it[0] == "$thread" }.map { it[1].toInt() }
            assertEquals(order.sorted(), order)
        }
        assertEquals(emptyList(), test.failures)
    }

    @Test
    fun `every entry logged as the sink is removed is written or counted`() = runBlocking {
        repeat(50) {
            val sink = Recorder()
            val test = RunnerUnderTest(sink)
            val loggers = List(3) { launch(Dispatchers.IO) { repeat(50) { test.log("$it") } } }
            launch(Dispatchers.IO) { test.remove() }.join()
            loggers.joinAll()

            eventually { test.runner.isDead }
            assertEquals(150, sink.entries.logged.size + test.health.dropped)
            assertEquals(1, sink.closes)
            assertEquals(0, sink.writesAfterClose)
        }
    }

    @Test
    fun `a close without time of a sink that hangs drops at once`() = runBlocking {
        val sink = hangingWrites()
        val test = RunnerUnderTest(sink)
        test.log("1", "2")
        entered.await()

        val close = test.runner.close(within(Duration.ZERO))

        assertEquals(mapOf(DropCause.CLOSED to 1L), test.health.droppedBy)
        assertEquals(Err(SinkError.TimedOut(2)), close?.await())
        release.open()
    }

    @Test
    fun `a log call that comes as a worker dies before it got anywhere is not forgotten`() = runBlocking {
        repeat(50) {
            val isFull = atomic(true)
            val host = HostRecorder(onStep = { if (isFull.value) error("died") })
            // A write that fails is news, and to tell of that is what the next worker dies in as it begins.
            val sink = Recorder(
                onFailure = SinkFailure.Drop(Duration.ZERO),
                capacity = 100_000,
                onWrite = { if (isFull.value) error("full") },
            )
            val test = RunnerUnderTest(sink, host = host)
            val loggers = List(4) { launch(Dispatchers.IO) { repeat(5_000) { test.log("meanwhile") } } }
            loggers.joinAll()
            isFull.value = false

            test.log("last")

            // A worker that dies only after that leaves the entry to the next call.
            eventually {
                test.log("later")
                "last" in sink.messages
            }
        }
    }
}
