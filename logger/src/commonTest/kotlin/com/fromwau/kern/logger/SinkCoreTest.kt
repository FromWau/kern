package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.ResultError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TestTimeSource
import kotlin.time.TimeMark

private data object Offline : ResultError

/** Every step of a sink's life, in the orders that threads can bring them in. */
class SinkCoreTest {
    private val clock = TestTimeSource()
    private val written: EmptyResult<SinkError> = Ok(Unit)
    private val offline = Err(SinkError.Dropped(Offline))
    private val drop = SinkFailure.Drop(1.seconds)
    private val retry = SinkFailure.Retry(1.seconds)
    private val growing = SinkFailure.Retry(1.seconds, atMost = 4.seconds)

    /** One sink with its queue, told what happens to it one action at a time. */
    private inner class Sink(private val onFailure: SinkFailure = drop) {
        private val waiting = ArrayDeque<Long>()
        private var newest = 0L
        var core = SinkCore()
            private set

        fun log(count: Int = 1) = repeat(count) { waiting.addLast(++newest) }

        fun tell(action: Action): Todo {
            val next = next(core, action, onFailure, QueueView(waiting.firstOrNull(), newest), clock.markNow())
            core = next.core
            if (next.todo.losesQueued()) waiting.clear()
            return next.todo
        }

        fun ask(): Todo = tell(Action.Ask)

        /** Reports [call] and asks for what is next where that is what the report leads to, as the worker does. */
        fun returned(call: Call, result: EmptyResult<SinkError>, spread: Double = 0.0): Todo =
            tell(Action.Returned(call, result, spread)).thenAsked()

        private fun Todo.thenAsked(): Todo = when (this) {
            Todo.Ask -> ask()
            is Todo.Lose -> copy(then = then.thenAsked())
            else -> this
        }

        fun closeWithin(timeout: Duration): Todo = tell(Action.Close(clock.markNow() + timeout))

        fun removeWithin(timeout: Duration): Todo = tell(Action.Remove(clock.markNow() + timeout))

        /** Takes the oldest [size] entries, as [Todo.Take] asks. */
        fun take(size: Int = 1): Batch {
            val first = waiting.first()
            return Batch(List(size) { entry("${waiting.removeFirst()}") }, first)
        }

        /** Logs [size] entries and begins their write. */
        fun writing(size: Int = 1): Call.Write {
            log(size)
            assertEquals(Todo.Take, ask())
            return assertIs<Todo.Write>(tell(Action.Took(take(size)))).call
        }

        fun closing(): Call.Close = assertIs<Todo.Close>(ask()).call

        /** Begins the close of a removed sink whose time is over. */
        fun closingLate(): Call.Close {
            val watch = assertIs<Todo.Watch>(ask())
            assertEquals(clock.markNow() + LATE_CLOSE_GRACE, watch.mark)
            return assertIs<Todo.Close>(watch.then).call
        }

        /** Has the sink close, which ends with [result]. */
        fun closed(result: EmptyResult<SinkError> = written) {
            val _ = closeWithin(5.seconds)
            assertEquals(Todo.Sleep, returned(closing(), result))
        }
    }

    private fun entry(message: String) = LogEntry(Instant.DISTANT_PAST, "app", LogLevel.INFO, message)

    private fun Todo.losesQueued(): Boolean = when (this) {
        is Todo.LoseQueued -> true
        is Todo.Lose -> then.losesQueued()
        else -> false
    }

    private fun watch(time: Duration, then: Todo) = Todo.Watch(clock.markNow() + time, then)

    private fun lost(call: Call.Write, cause: DropCause, then: Todo) = Todo.Lose(call.batch.entries, cause, then)

    private fun closed(result: EmptyResult<SinkError>) = SinkCore(Phase.Between.Closed(result))

    // Writing

    @Test
    fun `an idle sink with nothing queued sleeps`() {
        val sink = Sink()

        assertEquals(Todo.Sleep, sink.ask())
        assertEquals(SinkCore(), sink.core)
    }

    @Test
    fun `an idle sink takes what is queued and writes it`() {
        val sink = Sink()
        sink.log(2)
        assertEquals(Todo.Take, sink.ask())
        val batch = sink.take(2)

        val call = assertIs<Todo.Write>(sink.tell(Action.Took(batch))).call

        assertSame(batch, call.batch)
        assertEquals(Phase.Calling.Writing(call, clock.markNow()), sink.core.phase)
    }

    @Test
    fun `no second call begins while one runs`() {
        val sink = Sink()
        val _ = sink.writing()
        sink.log()
        val before = sink.core

        assertEquals(Todo.Sleep, sink.ask())
        assertEquals(before, sink.core)
    }

    @Test
    fun `a write that went through is followed by the next batch`() {
        val sink = Sink()
        val call = sink.writing()
        sink.log()

        assertEquals(Todo.Take, sink.returned(call, written))
        assertEquals(SinkCore(), sink.core)
    }

    @Test
    fun `a second report of the same call changes nothing`() {
        val sink = Sink()
        val first = sink.writing()
        val _ = sink.returned(first, written)
        val _ = sink.writing()
        val before = sink.core

        assertEquals(Todo.End, sink.returned(first, offline))
        assertEquals(before, sink.core)
    }

    @Test
    fun `a batch taken during a call takes its place and the report of the first changes nothing`() {
        val sink = Sink()
        val first = sink.writing()
        sink.log()

        val second = assertIs<Todo.Write>(sink.tell(Action.Took(sink.take()))).call
        val before = sink.core

        assertEquals(Phase.Calling.Writing(second, clock.markNow()), before.phase)
        assertEquals(Todo.End, sink.returned(first, offline))
        assertEquals(before, sink.core)
    }

    @Test
    fun `a report begins no call and has the worker ask`() {
        val sink = Sink(retry)
        val call = sink.writing()
        sink.log()

        assertEquals(Todo.Ask, sink.tell(Action.Returned(call, written, spread = 0.0)))
        assertEquals(SinkCore(), sink.core)

        val failing = sink.writing()
        assertEquals(Todo.Ask, sink.tell(Action.Returned(failing, offline, spread = 0.0)))
        assertEquals(Phase.Retrying(failing.batch, clock.markNow() + 1.seconds, failures = 1), sink.core.phase)
    }

    /** The transform left nothing of it. */
    private fun Call.Write.leftOut(): Call.Write = also { it.batch.transformedTo(emptyList()) }

    @Test
    fun `a batch whose warning took the time of a close is lost to it and the sink closed again`() {
        val sink = Sink()
        sink.closed()
        val call = sink.writing()

        assertEquals(lost(call, DropCause.CLOSED, then = Todo.Ask), sink.tell(Action.Skipped(call)))
        assertEquals(SinkCore(), sink.core)
    }

    @Test
    fun `a batch nothing of was written leaves an open sink open and a closed one closed`() {
        val sink = Sink()
        assertEquals(Todo.Ask, sink.tell(Action.Skipped(sink.writing().leftOut())))
        assertEquals(SinkCore(), sink.core)

        sink.closed(offline)
        assertEquals(Todo.Ask, sink.tell(Action.Skipped(sink.writing().leftOut())))
        assertEquals(closed(offline), sink.core)
        assertEquals(Todo.Done, sink.closeWithin(5.seconds))
    }

    @Test
    fun `a close that comes while a closed sink skips a batch makes no call`() {
        val sink = Sink()
        sink.closed(offline)
        val call = sink.writing().leftOut()
        val _ = sink.closeWithin(5.seconds)

        val _ = sink.tell(Action.Skipped(call))

        assertEquals(Todo.Sleep, sink.ask())
        assertEquals(closed(offline), sink.core)
    }

    @Test
    fun `a skipped batch of a call the state has left changes nothing`() {
        val sink = Sink()
        val first = sink.writing()
        val _ = sink.returned(first, written)
        val second = sink.writing()
        val before = sink.core
        assertEquals(Todo.End, sink.tell(Action.Skipped(first)))
        assertEquals(before, sink.core)

        val _ = sink.removeWithin(Duration.ZERO)
        assertEquals(Todo.CloseAndEnd, sink.tell(Action.Skipped(second)))
    }

    // Failures under Drop

    @Test
    fun `under Drop a failed batch is lost and so is what is queued during the backoff`() {
        val sink = Sink(drop)
        val call = sink.writing(size = 2)
        assertEquals(lost(call, DropCause.FAILED, Todo.Sleep), sink.returned(call, offline))

        clock += 999.milliseconds
        sink.log()
        assertEquals(Todo.LoseQueued(DropCause.FAILED, Todo.Sleep), sink.ask())

        clock += 1.milliseconds
        sink.log()
        assertEquals(Todo.Take, sink.ask())
    }

    @Test
    fun `under Drop what waited behind a failed batch is lost with it`() {
        val sink = Sink(drop)
        val call = sink.writing()
        sink.log()

        assertEquals(
            lost(call, DropCause.FAILED, Todo.LoseQueued(DropCause.FAILED, Todo.Sleep)),
            sink.returned(call, offline),
        )
    }

    @Test
    fun `a flush does not end the backoff under Drop`() {
        val sink = Sink(drop)
        val _ = sink.returned(sink.writing(), offline)
        sink.log()

        assertEquals(Todo.WakeWorker, sink.tell(Action.Hurry))
        assertEquals(Todo.LoseQueued(DropCause.FAILED, Todo.Sleep), sink.ask())
    }

    @Test
    fun `the backoff under Drop outlasts a close`() {
        val sink = Sink(drop)
        val _ = sink.returned(sink.writing(), offline)
        sink.closed()
        val phase = sink.core.phase
        sink.log()

        assertEquals(Todo.LoseQueued(DropCause.FAILED, Todo.Sleep), sink.ask())
        assertEquals(phase, sink.core.phase)
    }

    // Rejected

    @Test
    fun `a rejected call loses the whole batch without a backoff under Drop and Retry`() {
        listOf(drop, retry).forEach { onFailure ->
            val sink = Sink(onFailure)
            val call = sink.writing(size = 2)
            sink.log()

            val todo = sink.returned(call, Err(SinkError.Rejected(Offline)))

            assertEquals(lost(call, DropCause.REJECTED, Todo.Take), todo)
            assertEquals(SinkCore(), sink.core)
        }
    }

    @Test
    fun `a rejection that names entries loses those alone`() {
        val sink = Sink(retry)
        val call = sink.writing(size = 3)
        val refused = listOf(call.batch.entries[1])

        val todo = sink.returned(call, Err(SinkError.Rejected(Offline, refused)))

        assertEquals(Todo.Lose(refused, DropCause.REJECTED, Todo.Sleep), todo)
    }

    @Test
    fun `a rejection that names no entry of the call loses none`() {
        val sink = Sink(retry)
        val call = sink.writing()
        val copy = call.batch.entries.map { it.copy() }

        assertEquals(Todo.Sleep, sink.returned(call, Err(SinkError.Rejected(Offline, copy))))
        assertEquals(SinkCore(), sink.core)
    }

    // Failures under Retry

    @Test
    fun `under Retry a failed batch is written again after the backoff and before what is behind it`() {
        val sink = Sink(retry)
        val call = sink.writing()
        sink.log()
        val due = clock.markNow() + 1.seconds
        assertEquals(Todo.SleepUntil(due), sink.returned(call, offline))

        clock += 999.milliseconds
        assertEquals(Todo.SleepUntil(due), sink.ask())

        clock += 1.milliseconds
        val again = assertIs<Todo.Write>(sink.ask()).call
        assertSame(call.batch, again.batch)
        assertEquals(Todo.Take, sink.returned(again, written))
    }

    /** Lets each of [count] tries of a new batch fail, and gives the pause after each. */
    private fun Sink.pauses(count: Int, spread: Double = 0.0): List<Duration> {
        var call = writing()
        return List(count) {
            val failed = clock.markNow()
            val due = assertIs<Todo.SleepUntil>(returned(call, offline, spread)).mark
            clock += due - failed
            call = assertIs<Todo.Write>(ask()).call
            due - failed
        }.also { val _ = returned(call, written) }
    }

    @Test
    fun `the pause stays the same without a limit and grows up to one that is given`() {
        assertEquals(List(4) { 1.seconds }, Sink(retry).pauses(4))
        assertEquals(listOf(1.seconds, 2.seconds, 4.seconds, 4.seconds), Sink(growing).pauses(4))
        assertEquals(listOf(750.milliseconds, 1.5.seconds), Sink(growing).pauses(2, spread = 1.0))
    }

    @Test
    fun `the pause starts over once a write went through`() {
        val sink = Sink(growing)
        val _ = sink.pauses(3)

        assertEquals(listOf(1.seconds, 2.seconds), sink.pauses(2))
    }

    @Test
    fun `a flush during the backoff has the batch tried at once and starts the pause over`() {
        val sink = Sink(growing)
        val _ = sink.returned(sink.writing(), offline)
        clock += 1.seconds
        val _ = sink.returned(assertIs<Todo.Write>(sink.ask()).call, offline)

        assertEquals(Todo.WakeWorker, sink.tell(Action.Hurry))

        val call = assertIs<Todo.Write>(sink.ask()).call
        assertEquals(Todo.SleepUntil(clock.markNow() + 1.seconds), sink.returned(call, offline))
    }

    @Test
    fun `a flush during a write that then fails has it tried again at once and only once`() {
        val sink = Sink(retry)
        val call = sink.writing()
        assertEquals(Todo.Done, sink.tell(Action.Hurry))

        val again = assertIs<Todo.Write>(sink.returned(call, offline)).call

        assertSame(call.batch, again.batch)
        assertEquals(Todo.SleepUntil(clock.markNow() + 1.seconds), sink.returned(again, offline))
    }

    @Test
    fun `a flush of a sink with nothing to do changes nothing`() {
        val sink = Sink(retry)

        assertEquals(Todo.Done, sink.tell(Action.Hurry))
        assertEquals(SinkCore(), sink.core)
    }

    // Closing

    @Test
    fun `a close writes what is queued first and then closes once`() {
        val sink = Sink()
        sink.log()
        assertEquals(watch(5.seconds, Todo.WakeWorker), sink.closeWithin(5.seconds))
        assertEquals(Todo.Take, sink.ask())
        val write = assertIs<Todo.Write>(sink.tell(Action.Took(sink.take()))).call

        val close = assertIs<Todo.Close>(sink.returned(write, written)).call

        assertEquals(Todo.Sleep, sink.returned(close, offline))
        assertEquals(closed(offline), sink.core)
        assertEquals(Todo.Sleep, sink.ask())
    }

    @Test
    fun `a close of a sink never written to closes it`() {
        val sink = Sink()

        sink.closed()

        assertEquals(closed(written), sink.core)
    }

    @Test
    fun `a close does not wait for entries logged after it`() {
        val sink = Sink()
        val write = sink.writing()
        assertEquals(watch(5.seconds, Todo.Done), sink.closeWithin(5.seconds))
        sink.log()

        val close = assertIs<Todo.Close>(sink.returned(write, written)).call

        assertEquals(Todo.Take, sink.returned(close, written))
        assertEquals(closed(written), sink.core)
    }

    @Test
    fun `a close of a closed sink keeps its result and makes no call`() {
        val sink = Sink()
        sink.closed(offline)

        assertEquals(Todo.Done, sink.closeWithin(5.seconds))
        assertEquals(closed(offline), sink.core)
    }

    @Test
    fun `a close that is rejected closes the sink all the same and loses nothing`() {
        listOf(drop, retry).forEach { onFailure ->
            val sink = Sink(onFailure)
            val rejected = Err(SinkError.Rejected(Offline))

            sink.closed(rejected)

            assertEquals(closed(rejected), sink.core)
        }
    }

    @Test
    fun `a close that finds the sink closing shares that close`() {
        val sink = Sink()
        val _ = sink.closeWithin(5.seconds)
        val close = sink.closing()

        assertEquals(watch(5.seconds, Todo.Done), sink.closeWithin(5.seconds))

        assertEquals(Todo.Sleep, sink.returned(close, offline))
        assertEquals(closed(offline), sink.core)
    }

    @Test
    fun `a close that finds the sink closing with entries behind it has them written and closes again`() {
        val sink = Sink()
        val _ = sink.closeWithin(5.seconds)
        val first = sink.closing()
        sink.log()
        assertEquals(watch(5.seconds, Todo.Done), sink.closeWithin(5.seconds))

        assertEquals(Todo.Take, sink.returned(first, written))
        assertEquals(Phase.Between.Closed(written), sink.core.phase)
        val write = assertIs<Todo.Write>(sink.tell(Action.Took(sink.take()))).call
        val second = assertIs<Todo.Close>(sink.returned(write, written)).call
        assertEquals(Todo.Sleep, sink.returned(second, offline))
        assertEquals(closed(offline), sink.core)
    }

    @Test
    fun `two closes before the worker looks lead to one call`() {
        val sink = Sink()
        val _ = sink.closeWithin(5.seconds)
        val _ = sink.closeWithin(1.seconds)

        assertEquals(Todo.Sleep, sink.returned(sink.closing(), written))
        assertEquals(closed(written), sink.core)
    }

    @Test
    fun `a write after a close reopens the sink and the next close closes it again`() {
        val sink = Sink()
        sink.closed(offline)

        val write = sink.writing()
        assertEquals(Todo.Sleep, sink.returned(write, written))
        assertEquals(SinkCore(), sink.core)

        sink.closed(written)
        assertEquals(closed(written), sink.core)
    }

    @Test
    fun `a close during the backoff has the batch tried at once and then at the first pause`() {
        val sink = Sink(growing)
        val _ = sink.returned(sink.writing(), offline)
        clock += 1.seconds
        val _ = sink.returned(assertIs<Todo.Write>(sink.ask()).call, offline)
        assertEquals(watch(60.seconds, Todo.WakeWorker), sink.closeWithin(60.seconds))

        repeat(3) {
            val call = assertIs<Todo.Write>(sink.ask()).call
            assertEquals(Todo.SleepUntil(clock.markNow() + 1.seconds), sink.returned(call, offline))
            clock += 1.seconds
        }
        val last = assertIs<Todo.Write>(sink.ask()).call
        val _ = assertIs<Todo.Close>(sink.returned(last, written))
    }

    @Test
    fun `a close during a write that then fails has it tried again at once`() {
        val sink = Sink(retry)
        val call = sink.writing()
        val _ = sink.closeWithin(5.seconds)

        val again = assertIs<Todo.Write>(sink.returned(call, offline)).call

        assertSame(call.batch, again.batch)
    }

    // A close out of time

    @Test
    fun `a close out of time loses what is queued and leaves the write to land`() {
        val sink = Sink()
        val write = sink.writing()
        sink.log(2)
        val _ = sink.closeWithin(1.seconds)
        clock += 1.seconds

        assertEquals(Todo.LoseQueued(DropCause.CLOSED, Todo.Done), sink.tell(Action.DeadlinePassed))
        assertEquals(Todo.Done, sink.tell(Action.DeadlinePassed))

        val _ = assertIs<Todo.Close>(sink.returned(write, written))
    }

    @Test
    fun `a write that fails after its close ran out of time is lost to the close under Retry`() {
        val sink = Sink(retry)
        val write = sink.writing()
        val _ = sink.closeWithin(1.seconds)
        clock += 1.seconds
        assertEquals(Todo.Done, sink.tell(Action.DeadlinePassed))

        val lost = assertIs<Todo.Lose>(sink.returned(write, offline))

        assertEquals(lost(write, DropCause.CLOSED, lost.then), lost)
        val _ = assertIs<Todo.Close>(lost.then)
    }

    @Test
    fun `a write that fails after its close ran out of time is lost to the failure under Drop`() {
        val sink = Sink(drop)
        val write = sink.writing()
        val _ = sink.closeWithin(1.seconds)
        clock += 1.seconds
        assertEquals(Todo.Done, sink.tell(Action.DeadlinePassed))

        val lost = assertIs<Todo.Lose>(sink.returned(write, offline))

        assertEquals(lost(write, DropCause.FAILED, lost.then), lost)
        assertEquals(clock.markNow() + 1.seconds, sink.core.dropsUntil)
        val close = assertIs<Todo.Close>(lost.then).call
        assertEquals(Todo.Sleep, sink.returned(close, written))
    }

    @Test
    fun `an entry logged after a close ran out of time is written once the sink is closed`() {
        val sink = Sink()
        val write = sink.writing()
        val _ = sink.closeWithin(Duration.ZERO)
        sink.log()

        val close = assertIs<Todo.Close>(sink.returned(write, written)).call

        assertEquals(Todo.Take, sink.returned(close, written))
    }

    @Test
    fun `a close that gives up during the backoff loses the batch and what is behind it`() {
        val sink = Sink(retry)
        val write = sink.writing()
        val _ = sink.closeWithin(500.milliseconds)
        val again = assertIs<Todo.Write>(sink.returned(write, offline)).call
        sink.log()
        val _ = sink.closeWithin(500.milliseconds)
        val third = assertIs<Todo.Write>(sink.returned(again, offline)).call
        assertEquals(Todo.SleepUntil(clock.markNow() + 500.milliseconds), sink.returned(third, offline))
        clock += 500.milliseconds

        assertEquals(
            lost(write, DropCause.CLOSED, Todo.LoseQueued(DropCause.CLOSED, Todo.WakeWorker)),
            sink.tell(Action.DeadlinePassed),
        )
        val _ = sink.closing()
    }

    @Test
    fun `a worker that asks past the deadline gives up as the deadline itself does`() {
        val sink = Sink(retry)
        val write = sink.writing()
        val _ = sink.returned(write, offline)
        sink.log()
        val _ = sink.closeWithin(500.milliseconds)
        clock += 500.milliseconds

        val lost = assertIs<Todo.Lose>(sink.ask())

        assertEquals(write.batch.entries, lost.entries)
        val queued = assertIs<Todo.LoseQueued>(lost.then)
        assertEquals(DropCause.CLOSED, queued.cause)
        val _ = assertIs<Todo.Close>(queued.then)
        assertEquals(Todo.Done, sink.tell(Action.DeadlinePassed))
    }

    @Test
    fun `a close without time loses what is queued at once and still closes`() {
        val sink = Sink()
        sink.log(3)

        assertEquals(Todo.LoseQueued(DropCause.CLOSED, Todo.WakeWorker), sink.closeWithin(Duration.ZERO))
        assertEquals(Todo.Sleep, sink.returned(sink.closing(), written))
    }

    @Test
    fun `a close that gives up before the worker asks leaves it nothing to take`() {
        val sink = Sink()
        sink.log()
        val _ = sink.closeWithin(1.seconds)
        clock += 1.seconds
        assertEquals(Todo.LoseQueued(DropCause.CLOSED, Todo.WakeWorker), sink.tell(Action.DeadlinePassed))

        assertEquals(Todo.Sleep, sink.returned(sink.closing(), written))
    }

    @Test
    fun `the shorter of two closes gives up for both`() {
        val sink = Sink()
        sink.log()
        val _ = sink.closeWithin(60.seconds)
        val _ = sink.closeWithin(1.seconds)
        clock += 1.seconds

        assertEquals(Todo.LoseQueued(DropCause.CLOSED, Todo.WakeWorker), sink.tell(Action.DeadlinePassed))
    }

    @Test
    fun `a close after one that ran out of time gets its own time`() {
        val sink = Sink(retry)
        val write = sink.writing()
        val _ = sink.closeWithin(Duration.ZERO)
        sink.log()
        val _ = sink.closeWithin(5.seconds)

        assertEquals(watch(5.seconds, Todo.Done), sink.tell(Action.DeadlinePassed))

        val again = assertIs<Todo.Write>(sink.returned(write, offline)).call
        assertEquals(Todo.Take, sink.returned(again, written))
    }

    @Test
    fun `a deadline that nothing waits for any more changes nothing`() {
        val sink = Sink()
        sink.closed()
        sink.log()
        val before = sink.core
        clock += 5.seconds

        assertEquals(Todo.Done, sink.tell(Action.DeadlinePassed))
        assertEquals(before, sink.core)
    }

    // Removal

    @Test
    fun `a removed sink writes all it holds and closes and is dead`() {
        val sink = Sink()
        sink.log(2)
        assertEquals(watch(5.seconds, Todo.WakeWorker), sink.removeWithin(5.seconds))
        assertEquals(Todo.Take, sink.ask())
        val first = assertIs<Todo.Write>(sink.tell(Action.Took(sink.take()))).call
        assertEquals(Todo.Take, sink.returned(first, written))
        val second = assertIs<Todo.Write>(sink.tell(Action.Took(sink.take()))).call

        val close = assertIs<Todo.Close>(sink.returned(second, written)).call

        assertEquals(Todo.End, sink.returned(close, offline))
        assertEquals(Phase.Dead.Closed(offline), sink.core.phase)
    }

    @Test
    fun `a removed sink that is closed already is not closed again`() {
        val sink = Sink()
        sink.closed(offline)

        assertEquals(watch(5.seconds, Todo.WakeWorker), sink.removeWithin(5.seconds))

        assertEquals(Todo.End, sink.ask())
        assertEquals(Phase.Dead.Closed(offline), sink.core.phase)
    }

    @Test
    fun `a removal during a close writes what came behind it and closes again`() {
        val sink = Sink()
        val _ = sink.closeWithin(5.seconds)
        val close = sink.closing()
        sink.log()
        assertEquals(watch(5.seconds, Todo.Done), sink.removeWithin(5.seconds))

        assertEquals(Todo.Take, sink.returned(close, written))
        val write = assertIs<Todo.Write>(sink.tell(Action.Took(sink.take()))).call
        val last = assertIs<Todo.Close>(sink.returned(write, written)).call
        assertEquals(Todo.End, sink.returned(last, written))
    }

    @Test
    fun `a removal during a close with nothing behind it ends with that close`() {
        val sink = Sink()
        val _ = sink.closeWithin(5.seconds)
        val close = sink.closing()
        val _ = sink.removeWithin(5.seconds)

        assertEquals(Todo.End, sink.returned(close, offline))
        assertEquals(Phase.Dead.Closed(offline), sink.core.phase)
    }

    @Test
    fun `a removal during the backoff has the batch tried at once and gives up at its deadline`() {
        val sink = Sink(SinkFailure.Retry(60.seconds))
        val _ = sink.returned(sink.writing(), offline)
        sink.log()
        assertEquals(watch(5.seconds, Todo.WakeWorker), sink.removeWithin(5.seconds))
        val deadline = clock.markNow() + 5.seconds

        val call = assertIs<Todo.Write>(sink.ask()).call
        assertEquals(Todo.SleepUntil(deadline), sink.returned(call, offline))
        clock += 5.seconds

        assertEquals(
            lost(call, DropCause.CLOSED, Todo.LoseQueued(DropCause.CLOSED, Todo.WakeWorker)),
            sink.tell(Action.DeadlinePassed),
        )
        assertEquals(Todo.End, sink.returned(sink.closingLate(), written))
        assertEquals(Phase.Dead.Closed(written), sink.core.phase)
    }

    @Test
    fun `a removed sink is let go of in a write that outlasts the deadline`() {
        val sink = Sink()
        val write = sink.writing(size = 2)
        sink.log()
        assertEquals(watch(5.seconds, Todo.Done), sink.removeWithin(5.seconds))
        clock += 5.seconds

        assertEquals(
            lost(write, DropCause.CLOSED, Todo.LoseQueued(DropCause.CLOSED, Todo.Done)),
            sink.tell(Action.DeadlinePassed),
        )
        assertEquals(Phase.Dead.LetGo(write), sink.core.phase)
        assertEquals(Todo.Done, sink.tell(Action.DeadlinePassed))
    }

    @Test
    fun `a write that returns after the sink was let go of changes nothing and has the sink closed`() {
        listOf(written, offline, Err(SinkError.Rejected(Offline))).forEach { result ->
            val sink = Sink(retry)
            val write = sink.writing()
            val _ = sink.removeWithin(Duration.ZERO)
            val before = sink.core

            assertEquals(Todo.CloseAndEnd, sink.returned(write, result))
            assertEquals(before, sink.core)
        }
    }

    @Test
    fun `a removed sink is let go of in a close that outlasts the deadline`() {
        val sink = Sink()
        val _ = sink.removeWithin(5.seconds)
        val close = sink.closing()
        clock += 5.seconds

        assertEquals(Todo.Done, sink.tell(Action.DeadlinePassed))
        assertEquals(Phase.Dead.LetGo(close), sink.core.phase)

        assertEquals(Todo.End, sink.returned(close, written))
        assertEquals(Phase.Dead.LetGo(close), sink.core.phase)
    }

    @Test
    fun `a write that returns before the removal gives up is not lost`() {
        val sink = Sink()
        val write = sink.writing()
        val _ = sink.removeWithin(5.seconds)
        clock += 5.seconds

        val watch = assertIs<Todo.Watch>(sink.returned(write, written))
        val close = assertIs<Todo.Close>(watch.then).call

        assertEquals(watch(LATE_CLOSE_GRACE, Todo.Done), sink.tell(Action.DeadlinePassed))
        assertEquals(Todo.End, sink.returned(close, written))
        assertEquals(Phase.Dead.Closed(written), sink.core.phase)
    }

    /** Follows [todo] and nothing else for a sink that hangs in its close, up to when nothing is left to watch. */
    private fun Sink.followWhileCloseHangs(todo: Todo) {
        val watches = mutableListOf<TimeMark>()

        fun follow(todo: Todo) {
            when (todo) {
                is Todo.Watch -> {
                    watches += todo.mark
                    follow(todo.then)
                }
                is Todo.Lose -> follow(todo.then)
                is Todo.LoseQueued -> follow(todo.then)
                Todo.WakeWorker -> follow(ask())
                else -> Unit
            }
        }
        follow(todo)
        // More rounds than any order of these watches needs.
        repeat(10) {
            val next = watches.minByOrNull { -it.elapsedNow() } ?: return
            watches -= next
            clock += maxOf(-next.elapsedNow(), Duration.ZERO)
            follow(tell(Action.DeadlinePassed))
        }
    }

    @Test
    fun `a removal without time of an idle sink lets go of a close that hangs`() {
        val sink = Sink()
        val start = clock.markNow()

        sink.followWhileCloseHangs(sink.removeWithin(Duration.ZERO))

        val _ = assertIs<Call.Close>(assertIs<Phase.Dead.LetGo>(sink.core.phase).call)
        assertEquals(LATE_CLOSE_GRACE, start.elapsedNow())
    }

    @Test
    fun `a removal that gave up during the backoff lets go of a close that hangs`() {
        val sink = Sink(SinkFailure.Retry(60.seconds))
        val _ = sink.returned(sink.writing(), offline)
        val start = clock.markNow()
        val watch = assertIs<Todo.Watch>(sink.removeWithin(5.seconds))
        val again = assertIs<Todo.Write>(sink.ask()).call
        val _ = sink.returned(again, offline)

        sink.followWhileCloseHangs(watch.copy(then = Todo.Done))

        val _ = assertIs<Call.Close>(assertIs<Phase.Dead.LetGo>(sink.core.phase).call)
        assertEquals(5.seconds + LATE_CLOSE_GRACE, start.elapsedNow())
    }

    @Test
    fun `a close that begins as a write returns after the deadline is let go of when it hangs`() {
        val sink = Sink()
        val write = sink.writing()
        val _ = sink.removeWithin(5.seconds)
        clock += 6.seconds
        val start = clock.markNow()

        sink.followWhileCloseHangs(sink.returned(write, written))

        val _ = assertIs<Call.Close>(assertIs<Phase.Dead.LetGo>(sink.core.phase).call)
        assertEquals(LATE_CLOSE_GRACE, start.elapsedNow())
    }

    @Test
    fun `a close that began in time is let go of at the deadline of the removal`() {
        val sink = Sink()
        val start = clock.markNow()

        sink.followWhileCloseHangs(sink.removeWithin(5.seconds))

        val _ = assertIs<Call.Close>(assertIs<Phase.Dead.LetGo>(sink.core.phase).call)
        assertEquals(5.seconds, start.elapsedNow())
    }

    @Test
    fun `a late close that returns within its grace ends the sink as closed`() {
        val sink = Sink()
        assertEquals(Todo.WakeWorker, sink.removeWithin(Duration.ZERO))
        val close = sink.closingLate()
        clock += LATE_CLOSE_GRACE - 1.milliseconds
        assertEquals(watch(1.milliseconds, Todo.Done), sink.tell(Action.DeadlinePassed))

        assertEquals(Todo.End, sink.returned(close, offline))
        assertEquals(Phase.Dead.Closed(offline), sink.core.phase)
    }

    @Test
    fun `a removal takes over from a close and its time`() {
        val sink = Sink()
        val write = sink.writing()
        val _ = sink.closeWithin(1.seconds)
        val _ = sink.removeWithin(5.seconds)
        clock += 1.seconds

        assertEquals(watch(4.seconds, Todo.Done), sink.tell(Action.DeadlinePassed))
        assertEquals(write, assertIs<Phase.Calling>(sink.core.phase).call)
    }

    @Test
    fun `a close or a second removal of a removed sink changes nothing`() {
        val sink = Sink()
        val _ = sink.writing()
        val _ = sink.removeWithin(5.seconds)
        val before = sink.core

        assertEquals(Todo.Done, sink.closeWithin(Duration.ZERO))
        assertEquals(Todo.Done, sink.removeWithin(Duration.ZERO))
        assertEquals(before, sink.core)
    }

    // A close that could not be made

    @Test
    fun `a close that could not be made leaves the sink open and the next one tries again`() {
        val sink = Sink()
        val _ = sink.closeWithin(5.seconds)

        assertEquals(Todo.Ask, sink.tell(Action.Unmade(sink.closing(), offline)))

        assertEquals(SinkCore(), sink.core)
        assertEquals(Todo.Sleep, sink.ask())
        sink.closed()
    }

    @Test
    fun `a removed sink whose close could not be made is dead and does not count as closed`() {
        val sink = Sink()
        val _ = sink.removeWithin(5.seconds)

        assertEquals(Todo.End, sink.tell(Action.Unmade(sink.closing(), offline)))

        assertEquals(Phase.Dead.Unclosed(offline), sink.core.phase)
        assertEquals(Todo.End, sink.ask())
        assertEquals(Todo.Done, sink.tell(Action.DeadlinePassed))
    }

    @Test
    fun `entries behind a close that could not be made are written before the next try`() {
        val sink = Sink()
        val _ = sink.closeWithin(5.seconds)
        val close = sink.closing()
        sink.log()
        val _ = sink.removeWithin(5.seconds)

        assertEquals(Todo.Ask, sink.tell(Action.Unmade(close, offline)))

        assertEquals(Todo.Take, sink.ask())
        val write = assertIs<Todo.Write>(sink.tell(Action.Took(sink.take()))).call
        val again = assertIs<Todo.Close>(sink.returned(write, written)).call
        assertEquals(Todo.End, sink.returned(again, written))
        assertEquals(Phase.Dead.Closed(written), sink.core.phase)
    }

    @Test
    fun `a close that could not be made after the sink was let go of in it changes nothing`() {
        val sink = Sink()
        val _ = sink.removeWithin(5.seconds)
        val close = sink.closing()
        clock += 5.seconds
        val _ = sink.tell(Action.DeadlinePassed)

        assertEquals(Todo.End, sink.tell(Action.Unmade(close, offline)))
        assertEquals(Phase.Dead.LetGo(close), sink.core.phase)
    }

    @Test
    fun `nothing changes a dead sink`() {
        val sink = Sink()
        val _ = sink.removeWithin(5.seconds)
        assertEquals(Todo.End, sink.returned(sink.closing(), written))
        val before = sink.core

        assertEquals(Todo.End, sink.ask())
        assertEquals(Todo.Done, sink.tell(Action.Hurry))
        assertEquals(Todo.Done, sink.closeWithin(Duration.ZERO))
        assertEquals(Todo.Done, sink.removeWithin(Duration.ZERO))
        assertEquals(Todo.Done, sink.tell(Action.DeadlinePassed))
        assertEquals(before, sink.core)
    }
}
