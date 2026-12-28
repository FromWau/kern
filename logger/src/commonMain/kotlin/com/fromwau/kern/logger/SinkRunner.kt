@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.result.isError
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.jvm.JvmField
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

/**
 * Runs one sink: queues what is logged to it and has a worker of its own write that, retry it, close the sink and, once
 * it is removed, end. [next] decides what happens next, [SinkBooks] keeps the state and [SinkCalls] makes the calls.
 *
 * No function here throws, but creating a runner does where reading the sink's own `batch` or `gather` does. A [flush]
 * or [close] must not be asked for from inside a call into a sink, which would wait for itself: the caller looks at
 * the mark that [SinkHost.inside] sets.
 *
 * @param scope what the worker runs in, for as long as the program does. Its handler gets what a worker died of.
 * @param dispatchers makes a dispatcher that runs one task at a time and may be blocked: one is the worker's, and each
 *   deadline and each caller that waits has its own, as a sink that hangs blocks the worker's.
 */
internal class SinkRunner(
    configured: ConfiguredSink,
    name: String,
    onFailure: SinkFailure,
    private val capacity: Int,
    drop: DropPolicy,
    private val host: SinkHost,
    private val scope: CoroutineScope,
    private val dispatchers: () -> CoroutineDispatcher = ::sinkDispatcher,
) {
    /**
     * How many log calls had no room to queue their entry, for a log call to add to where it catches that itself. A
     * plain field, as a full stack has no room for a call: two threads that add at the same moment may count as one,
     * which is accepted.
     */
    @Volatile
    @JvmField
    var noRoom: Int = 0

    // The books count what the queue dropped when they next look.
    private val queue = EntryQueue(capacity, drop, onDropped = {})
    private val batch = when (val sink = configured.sink) {
        is SuspendingSink -> sink.batch
        is BatchSink -> MAX_BATCH
        else -> 1
    }
    private val books = SinkBooks(
        queue,
        onFailure,
        batch,
        tellsGivenUp = configured.sink is BatchSink,
        gather = (configured.sink as? SuspendingSink)?.gather ?: Duration.ZERO,
        host,
        noRoom = { noRoom },
    )
    private val calls = SinkCalls(configured, name, batch, books, host)

    private val dispatcher = dispatchers()
    private val wakes = Channel<Unit>(Channel.CONFLATED)

    // The worker started last; null before the first. Replaced by whichever call finds it ended first.
    private val worker = AtomicReference<Job?>(null)

    /**
     * Whether a step is on the stack, from before it asks until what came of it is published, which may run code of the
     * app's. A plain field is enough, as only [stepHere] reads it, where there is one thread.
     */
    private var isStepping = false

    /** Whether the sink is in the config, removed and still writing, closed for good or let go of. For outsiders. */
    val state: StateFlow<SinkState>
        get() = books.state

    /** What the sink lost and how it failed. For outsiders, but reading it brings it up to date. */
    val health: StateFlow<SinkHealth>
        get() = books.health

    /** The same for the logger itself, which reads none of its own flows, as for what a flush or close reports. */
    val healthNow: SinkHealth
        get() = books.healthNow

    /** How many entries wait, those being written included. */
    val queued: Int
        get() = queue.size

    /** How long the call into the sink that runs now has taken, its transform and warning included; null for none. */
    val busyFor: Duration?
        get() = books.busyFor

    /** Whether the sink was removed and is closed for good or let go of. */
    val isDead: Boolean
        get() = books.isDead

    /** Has the calls from the next one on use the settings and the transform of [configured], for the same sink. */
    fun configure(configured: ConfiguredSink) = calls.configured.store(configured)

    /**
     * Queues [entry], or drops one as the sink's [DropPolicy] says when the queue is full, or [entry] itself once the
     * sink was removed. Returns a log call in line for room, for [awaitRoom] or [leaveLine]; null for any other.
     */
    fun offer(
        entry: LogEntry,
        behindOwn: Boolean = false,
        mayWait: Boolean = true,
        sent: Sent? = null,
    ): Offered.Waiting? {
        val offered = try {
            queue.offer(entry, behindOwn, mayWait, sent)
        } catch (_: Throwable) {
            noRoom++
            return null
        }
        follow(offered)
        return offered as? Offered.Waiting
    }

    /** Waits until [caller] has room, or its entry or another is dropped, for at most its whole time since [start]. */
    fun awaitRoom(caller: Offered.Waiting, start: TimeMark) = leavingLine(caller) { queue.awaitRoom(caller, start) }

    /** Has the entry of [caller], whose log call cannot wait, take the place of another one now. */
    fun leaveLine(caller: Offered.Waiting) = leavingLine(caller) { queue.leaveLine(caller) }

    /**
     * Has all that is queued written at once. The answer comes once it is written or lost, once a write that began
     * after this failed and is to be retried, or at [by].
     */
    fun flush(by: TimeSource.Monotonic.ValueTimeMark): Asked<FlushEnd> = try {
        startAgainIfDied()
        val begun = books.flush()
        val _ = follow(begun.step.todo)
        asked(begun.wait, until = by) { flushHere(begun, by) }
    } catch (_: Throwable) {
        answered(books.stillQueued(error = null))
    }

    /**
     * Has all that is queued written and then the sink closed, unless nothing was written since its last close. What is
     * not written at [by] is lost, all but a write that runs then, and the sink closed all the same. The answer comes
     * by then or a [CLOSE_GRACE] later: how the sink closed, [SinkError.TimedOut] with how many entries were not
     * written in time, or [SinkError.ClosedAlready] for a sink that was removed.
     */
    fun close(by: TimeSource.Monotonic.ValueTimeMark): Asked<EmptyResult<SinkError>> = try {
        startAgainIfDied()
        val begun = books.close(by)
        val _ = follow(begun.step.todo)
        asked(begun.wait, until = by + CLOSE_GRACE) { closeHere(begun) }
    } catch (e: Throwable) {
        answered(Err(SinkError.Dropped(Thrown(e))))
    }

    /**
     * Takes no entry from now on, writes what is queued and closes the sink for good, all on the worker. At [by] what
     * is left is lost, and the sink let go of where a call into it still runs.
     */
    fun remove(by: TimeSource.Monotonic.ValueTimeMark) {
        try {
            startAgainIfDied()
            val _ = follow(books.remove(by))
        } catch (_: Throwable) {
            // Removed all the same. Without a worker or a watch it ends with the next flush.
        }
    }

    /** Counts [count] entries logged between [from] and [to] that the sink took and then lost by itself. */
    fun lostBySink(count: Long, from: Instant, to: Instant) {
        books.lostBySink(count, from, to)
        host.lost(LossReport(LoggerReport.Loss.LostBySink(count), "lost ${entries(count)} it had taken"))
    }

    /** Counts [entry] as lost to [error] though its write went well, as Node.js tells of a line later. */
    fun lostAfterWrite(entry: LogEntry, error: SinkError) = books.lostAfterWrite(entry, error)

    /** Reports what [source] threw for this sink, unless it threw one of that class before, for the same [key]. */
    fun threw(source: ThrowSource, message: String, thrown: Throwable, key: String = "") =
        calls.threw(source, message, thrown, key)

    private inline fun leavingLine(caller: Offered.Waiting, leave: () -> Offered.Outcome?) {
        val outcome = try {
            leave()
        } catch (_: Throwable) {
            // Out of line now, so that no later entry of its thread passes it.
            leaveLineOrNull(caller)
        }
        if (outcome != null) follow(outcome) else if (caller.isLost) noRoom++
    }

    private fun leaveLineOrNull(caller: Offered.Waiting): Offered.Outcome? = try {
        queue.leaveLine(caller)
    } catch (_: Throwable) {
        // Still in line, and gets its place as soon as there is room.
        null
    }

    /** Does what became of an entry asks for. Where that fails, the entry is in the books and the next one wakes. */
    private fun follow(offered: Offered) {
        try {
            when (offered) {
                Offered.Outcome.DroppedAtEnd -> Unit
                Offered.Outcome.ForIdleWorker, is Offered.Waiting -> wake()
                Offered.Outcome.Queued, Offered.Outcome.Dropped -> if (!hasWorker) wake()
                Offered.Outcome.DroppedFirst -> {
                    if (!hasWorker) wake()
                    host.lost(
                        LossReport(
                            LoggerReport.Loss.QueueFull(capacity),
                            "drops entries: its queue of $capacity is full",
                        ),
                    )
                }
            }
        } catch (_: Throwable) {
            // As above.
        }
    }

    private fun tell(action: Action): Todo = follow(books.tell(action))

    /** Does what of [todo] is not the worker's, and returns what is. */
    private fun follow(todo: Todo): Todo {
        val left = if (todo is Todo.Watch) todo.then.also { watch(todo.mark) } else todo
        if (left == Todo.WakeWorker) wake()
        return left
    }

    /** Has the state give up at [mark], unless what it was to give up on is over before. */
    private fun watch(mark: ComparableTimeMark) {
        val wait = books.watch(mark)
        val _ = scope.launch(dispatchers()) {
            withinLimit(-mark.elapsedNow()) { wait.over.join() }
            books.end(wait)
            if (!wait.over.isCompleted) {
                val _ = tell(Action.DeadlinePassed)
            }
        }
    }

    // The worker.

    private val hasWorker: Boolean
        get() = worker.load()?.isCompleted == false

    private fun wake() {
        if (hasWorker) {
            // One that was never started, as its starter failed right before; any other goes on as it is.
            val _ = worker.load()?.start()
        } else {
            startWorker()
        }
        val _ = wakes.trySend(Unit)
    }

    /** For a call that finds the state waiting for a worker that is no more. */
    private fun startAgainIfDied() {
        try {
            if (worker.load()?.isCompleted == true) startWorker()
        } catch (_: Throwable) {
            // The state is told what the call wants all the same, and the next call tries again.
        }
    }

    private fun startWorker() {
        val last = worker.load()
        if (last?.isCompleted == false || books.isDead) return
        // Lazy, so that of two threads here only one starts a worker.
        val next = scope.launch(dispatcher, CoroutineStart.LAZY) { work() }
        if (!worker.compareAndSet(last, next)) return next.cancel()
        try {
            val _ = next.start()
        } catch (e: Throwable) {
            next.cancel()
            books.startFailed(e)
        }
    }

    private suspend fun work() {
        // By this worker and before it asks: any other thread could end a call this one has begun meanwhile.
        var todo = stepping { endBrokenCall().also { books.started() } }
        while (true) {
            stepping { calls.tellGivenUp() }
            todo = when (val now = todo) {
                is Todo.Write -> {
                    var hasFailed = false
                    val next = stepping {
                        val report = calls.writeOrSend(now.call)
                        hasFailed = report is Action.Returned && report.result.isError()
                        tell(report)
                    }
                    // A retry without a pause would otherwise leave JS no turn for anything else.
                    if (hasFailed) yield()
                    next
                }
                is Todo.Close -> stepping { tell(calls.closeOrSend(now.call)) }
                Todo.Sleep -> Todo.Ask.also { wakes.receive() }
                is Todo.SleepUntil -> Todo.Ask.also { sleepUntil(now.mark) }
                Todo.CloseAndEnd -> return stepping { calls.closeLetGo() }
                Todo.End -> return
                Todo.Ask, Todo.Done, Todo.WakeWorker, Todo.Take, is Todo.Watch, is Todo.Lose, is Todo.LoseQueued ->
                    stepping { tell(Action.Ask) }
            }
        }
    }

    private inline fun <T> stepping(step: () -> T): T {
        isStepping = true
        try {
            return step()
        } finally {
            isStepping = false
        }
    }

    private suspend fun sleepUntil(mark: ComparableTimeMark) {
        val limit = -mark.elapsedNow()
        if (books.isGathering) {
            val _ = withTimeoutOrNull(limit) { wakes.receive() }
        } else {
            // The backoff of a sink that fails for ever must not keep a program on Node running.
            withinLimit(limit) { wakes.receive() }
        }
    }

    /** Ends the call that the last worker died in, if it did, and returns what is left to do. */
    private fun endBrokenCall(): Todo = books.endBrokenCall(
        SinkError.Dropped(Thrown(IllegalStateException("the sink's worker stopped during the call"))),
    )

    // A flush or close on the calling thread, where no thread can wait.

    /**
     * Makes the next call into the sink here and returns its report; null where there is none to make now, or where
     * this is asked for from inside another step, whose call is still running.
     */
    private fun stepHere(): Action? = if (isStepping) null else stepping { stepAlone() }

    private fun stepAlone(): Action? {
        // One that a worker died in: the next worker gets no turn before this returns.
        val _ = endBrokenCall()
        calls.tellGivenUp()
        val call = when (val todo = tell(Action.Ask)) {
            is Todo.Write -> todo.call
            is Todo.Close -> todo.call
            else -> return null
        }
        return try {
            val report = when (call) {
                is Call.Write -> calls.write(call)
                is Call.Close -> calls.close(call)
            }
            if (tell(report) == Todo.CloseAndEnd) calls.closeLetGo()
            report
        } catch (e: Throwable) {
            diedHere(call, e)
        }
    }

    /** Ends [call], which [thrown] ended outside of all that is caught in it, as failed, and returns its report. */
    private fun diedHere(call: Call, thrown: Throwable): Action {
        val error = SinkError.Dropped(Thrown(thrown))
        if (books.endBrokenCall(error) == Todo.CloseAndEnd) calls.closeLetGo()
        host.inside { host.failed(error, thrown) }
        return Action.Returned(call, Err(error), spread = 0.0)
    }

    private fun flushHere(begun: SinkBooks.Begun<FlushEnd>, by: TimeMark): FlushEnd {
        val answer = books.end(begun.wait)
        if (calls.isSuspending) return answer
        try {
            var hasFailed = false
            while (!books.isSettled(begun.target)) {
                val report = (if (by.hasPassedNow()) null else stepHere()) ?: return books.stillQueued(error = null)
                val isFailedAgain = hasFailed && books.isRetrying
                if (isFailedAgain) return books.stillQueued((report as? Action.Returned)?.result?.errorOrNull())
                hasFailed = books.isRetrying
                if (hasFailed) tryAgainNow()
            }
            return FlushEnd.Settled
        } finally {
            wake()
        }
    }

    private fun closeHere(begun: SinkBooks.Begun<EmptyResult<SinkError>>): EmptyResult<SinkError> {
        if (calls.isSuspending) {
            val end = books.end(begun.wait)
            // Nothing is left to write, and the worker makes a close still due.
            return if (end == Err(SinkError.TimedOut(0))) Ok(Unit) else end
        }
        try {
            var hasFailed = false
            while (!begun.wait.over.isCompleted) {
                val _ = stepHere() ?: break
                val isFailedAgain = hasFailed && books.isRetrying
                hasFailed = books.isRetrying
                if (isFailedAgain) {
                    val _ = tell(Action.Close(TimeSource.Monotonic.markNow()))
                } else if (hasFailed) {
                    tryAgainNow()
                }
            }
            return books.end(begun.wait)
        } finally {
            wake()
        }
    }

    private fun tryAgainNow() {
        val _ = tell(Action.Hurry)
    }

    private fun <T : Any> asked(wait: SinkWait<T>, until: ComparableTimeMark, runHere: () -> T) =
        Asked(wait, until, dispatchers, runHere, end = { books.end(wait) })

    private fun <T : Any> answered(answer: T): Asked<T> {
        val wait = SinkWait(look = { _ -> answer }, soFar = { answer })
        val _ = wait.over.complete()
        return Asked(wait, TimeSource.Monotonic.markNow(), dispatchers, runHere = { answer }, end = { answer })
    }
}
