@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.result.isError
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** How late the next try or the end of a gathering may come before a log call has the worker look at it. */
// Worked out at each use, as a full heap can break an initializer for good.
private inline val OVERDUE: Duration get() = 1.seconds

/** How many log calls share one look at the clock where there are no threads. */
private const val CALLS_PER_LOOK = 16

/** Whether a worker runs, and whether it was asked to look once more meanwhile. */
private const val IDLE = 0
private const val RUNNING = 1
private const val ASKED_AGAIN = 2

/**
 * Runs one sink: queues what is logged to it and has a worker of its own write that, retry it, close the sink and, once
 * it is removed, end. The worker is a task, started where there is something to do, of which only one runs at a time;
 * one that dies halfway is made up for by the next. [next] decides what happens next, [SinkBooks] keeps the state and
 * [SinkCalls] makes the calls.
 *
 * No function here throws. A [flush] or [close] must not be asked for from inside a call into a sink, which would wait
 * for itself: the caller looks at the mark that [SinkHost.stepping] and [SinkHost.inside] set.
 *
 * @param batch the most entries of one write.
 * @param gather how long entries wait for more to be written with them.
 * @param noRoomAt the marks of the sink's logger for log calls that had no room before they got here.
 * @param scope what the worker runs in, for as long as the program does. Its handler gets what a worker died of.
 * @param dispatchers makes a dispatcher that runs one task at a time and may be blocked: one is the worker's, and each
 *   deadline and each caller that waits has its own, as a sink that hangs blocks the worker's.
 */
internal class SinkRunner(
    configured: ConfiguredSink,
    name: String,
    onFailure: SinkFailure,
    capacity: Int,
    drop: DropPolicy,
    batch: Int,
    gather: Duration,
    private val host: SinkHost,
    private val scope: CoroutineScope,
    noRoomAt: IntArray = IntArray(Severity.OFF + 1),
    private val dispatchers: () -> CoroutineDispatcher = ::sinkDispatcher,
) {
    /** One number that [raise] marks where this had no room to queue an entry. */
    val noRoom = IntArray(1)

    private val queue = EntryQueue(capacity, drop)
    private val books = SinkBooks(
        queue,
        onFailure,
        batch,
        tellsGivenUp = configured.sink is BatchSink,
        sends = configured.sink is SuspendingSink,
        gather,
        host,
        NoRoomMarks(noRoomAt, noRoom, configured.config.leastSevere),
    )

    // Made ahead, as a log call says so of a full queue again and again, mostly for a report already made.
    private val queueFull =
        LossReport(LoggerReport.Loss.QueueFull(capacity), "drops entries: its queue of $capacity is full")
    private val waiter = Waiter(dispatchers)
    private val calls = SinkCalls(configured, name, batch, books, host)

    // Whoever changes it from IDLE makes the calls into the sink, and gives that back. Claimed by the worker on a stack
    // of its own, so a log call never holds a claim that it could lose.
    private val claim = AtomicInt(IDLE)

    // Whether the stack or heap was too full to start a worker or for one to go on. A plain field, as whoever finds
    // that has no room for a call.
    @Volatile
    private var isWakeLost = false

    // Whether a removal, a deadline or news may lack what follows from it, for want of room, until settle has done it.
    @Volatile
    private var isOwed = false

    // When the removal that was asked for is over; null for none.
    @Volatile
    private var removeBy: ComparableTimeMark? = null

    // When a worker is to look next, be it one that was just woken or by itself later; null for not at all. Only a
    // worker that looks takes it back, so that one that never came is seen by a later log call.
    @Volatile
    private var alarmAt: ComparableTimeMark? = null

    /** Counts the log calls that could look at [alarmAt], where there are no threads. */
    private var callsSeen = 0

    // The fields below are of whoever has the claim.

    // What rings then, to be ended once a worker looks before that.
    private var alarm: Job? = null

    // The call being made, until the books know what came of it, and what of it was sent last.
    private var inHand: Call? = null
    @Volatile
    private var sending: Step.Hand? = null

    // Whether a worker died, maybe just as it was given a call that it did not get to put in hand.
    @Volatile
    private var hasDied = false

    /** Whether the sink is in the config, removed and still writing, closed for good or let go of. For outsiders. */
    val state: StateFlow<SinkState>
        get() = books.state

    /** What the sink lost and how it failed. For outsiders, but reading it brings it up to date. */
    val health: StateFlow<SinkHealth>
        get() = books.health

    /** The same for the logger itself, which reads none of its own flows, as for what a flush or close reports. */
    val healthNow: SinkHealth
        get() = books.healthNow

    /** The settings in force. */
    val config: SinkConfig
        get() = calls.configured.load().config

    /** What [state] shows a moment later, for the logger itself. */
    val stateNow: SinkState
        get() = books.stateNow

    /** How many entries wait, those being written included. */
    val queued: Int
        get() = queue.size

    /** How many log calls stand still now, each until its entry has a place in the full queue or its time is over. */
    val waitingCalls: Int
        get() = queue.waitingCalls

    /** Whether a flush or a close has no answer yet, or a removal or a close has a deadline that still counts. */
    val isWaitedFor: Boolean
        get() = books.isWaitedFor

    /** How long the call into the sink that runs now has taken, its transform and warning included; null for none. */
    val busyFor: Duration?
        get() = books.busyFor

    /** Whether the sink was removed and is closed for good or let go of. */
    val isDead: Boolean
        get() = books.isDead

    /** Whether no call into the sink runs any more and none will: only then may another runner have the same sink. */
    val isOver: Boolean
        get() = books.isDead && !(books.isLetGo && isInCall)

    /** Has the calls from the next one on use the settings and the transform of [configured], for the same sink. */
    fun configure(configured: ConfiguredSink) {
        calls.configured.store(configured)
        books.lookForNoRoomFrom(configured.config.leastSevere, isToWiden = false)
    }

    /**
     * Says that [config] is about to be in force, for [configure] to be called once it is. Until then a log call
     * without room is noticed under both.
     */
    fun expect(config: SinkConfig) = books.lookForNoRoomFrom(config.leastSevere, isToWiden = true)

    /**
     * Queues [entry], or drops one as the sink's [DropPolicy] says when the queue is full, or [entry] itself once the
     * sink was removed. Returns a log call in line for room, for [awaitRoom] or [leaveLine]; null for any other.
     *
     * @param mayWait false for a held entry, offered under the logger's lock, where no code of the app's may run, by a
     *   flush or close. That is to ask this runner next, which tells of what came of the offer.
     * @param at the numbers of the log call's [Owed]. They say what it still owes, whichever calls a full heap ends.
     */
    fun offer(
        entry: LogEntry,
        behindOwn: Boolean = false,
        mayWait: Boolean = true,
        at: IntArray = intArrayOf(OWED_TO_ALL, OWED_TO_NONE),
    ): Offered.Waiting? {
        val offered = orWithoutRoom(
            call = { queue.offer(entry, behindOwn, mayWait, at) },
            failed = {
                settled(at)
                raise(noRoom, 0)
                // It may have the entry all the same, and then nothing woke the worker.
                isWakeLost = true
                return null
            },
        )
        // The entry is in the books, and the next call wakes.
        orWithoutRoom(call = { follow(offered, isReplay = !mayWait) }, failed = { isWakeLost = true })
        return offered as? Offered.Waiting
    }

    /** Says that an [offer] ended without a `catch` of its own, as on a full JVM heap, maybe as it woke the worker. */
    fun wakeBrokeOff() {
        isWakeLost = true
    }

    /** Waits until [caller] has room, or its entry or another is dropped, for at most its whole time since [start]. */
    fun awaitRoom(caller: Offered.Waiting, start: TimeMark) =
        leavingLine(caller) { queue.awaitRoom(caller, start) }

    /** Has the entry of [caller], whose log call cannot wait, take the place of another one now. */
    fun leaveLine(caller: Offered.Waiting) = leavingLine(caller) { queue.leaveLine(caller) }

    /**
     * Has all that is queued written at once. The answer comes once it is written or lost, once a write that began
     * after this failed and is to be retried, or at [by]. Null where the stack or the memory is full.
     */
    fun flush(by: TimeSource.Monotonic.ValueTimeMark): Asked<FlushEnd>? = orWithoutRoom(
        call = {
            catchUp()
            val begun = books.flush()
            val _ = follow(begun.todo)
            asked(begun.wait, until = by) { flushHere(begun, by) }
        },
        failed = {
            isWakeLost = true
            isOwed = true
            null
        },
    )

    /**
     * Has all that is queued written and then the sink closed, unless nothing was written since its last close. What is
     * not written at [by] is lost, all but a write that runs then, and the sink closed all the same. The answer comes
     * by then or a [CLOSE_GRACE] later: how the sink closed, or [SinkError.TimedOut] with how many entries were not
     * written in time. A sink that is removed, before this or meanwhile, closes in the time its removal has, and the
     * answer tells of that. Null where the stack or the memory is full.
     */
    fun close(by: TimeSource.Monotonic.ValueTimeMark): Asked<EmptyResult<SinkError>>? = orWithoutRoom(
        call = {
            catchUp()
            val begun = books.close(by)
            val _ = follow(begun.todo)
            asked(begun.wait, until = by + CLOSE_GRACE) { closeHere(begun) }
        },
        failed = {
            isWakeLost = true
            isOwed = true
            null
        },
    )

    /**
     * Takes no entry from now on, writes what is queued and closes the sink for good, all on the worker. At [by] what
     * is left is lost, and the sink let go of where a call into it still runs.
     */
    fun remove(by: TimeSource.Monotonic.ValueTimeMark) {
        removeBy = by
        isOwed = true
        orWithoutRoom(call = { catchUp() }, failed = { isWakeLost = true })
    }

    /** Whether [remove] was called. */
    val isRemoved: Boolean
        get() = removeBy != null

    /** Whether something of a removal, a deadline, news or a wake found no room, for [catchUp] to be called later. */
    val isBehind: Boolean
        get() = isOwed || isWakeDue && !isOver

    /** Does what found no room before, and starts the worker that could not start. */
    fun catchUp() {
        if (isOwed) {
            // Before the work, so that what comes to be owed meanwhile is seen.
            isOwed = false
            orWithoutRoom(call = { settle() }, failed = { isOwed = true })
        }
        if (isWakeDue) wakeOrNote()
    }

    /** Has all that may be owed done. To do it again changes nothing, so nobody notes which part of it is. */
    private fun settle() {
        val by = removeBy
        if (by != null) {
            books.remove(by)
            isWakeLost = true
        }
        if (books.hasNews) tellLater()
        watch()
    }

    /** Tells of the news in a task, as a collector resumed in place must not hold up or undo a change of the config. */
    private fun tellLater() {
        val telling = scope.launch(dispatchers()) { books.announce() }
        if (telling.isCancelled) isOwed = true
    }

    /** Counts [count] entries logged between [from] and [to] that the sink took and then lost by itself. */
    fun lostBySink(count: Long, from: Instant, to: Instant) {
        books.lostBySink(count, from, to)
        host.lost(LossReport(LoggerReport.Loss.LostBySink(count), "lost ${entries(count)} it had taken"))
    }

    /** Counts [entry] as lost to [error] though its write went well, as Node.js tells of a line later. */
    fun lostAfterWrite(entry: LogEntry, error: SinkError) {
        books.lostAfterWrite(entry, error)
        host.lost(LossReport(LoggerReport.Loss.NotWritten(error), "lost lines it had taken: ${printed(error)}"))
    }

    /** Reports what [source] threw for this sink, unless it threw one of that class before, for the same [key]. */
    fun threw(source: ThrowSource, message: String, thrown: Throwable, key: String = "") =
        calls.threw(source, message, thrown, key)

    private inline fun leavingLine(caller: Offered.Waiting, leave: () -> Offered.Outcome?) {
        // Where it breaks off, out of line now, so that no later entry of its thread passes it.
        val outcome = orWithoutRoom(call = leave, failed = { leaveLineOrNull(caller) }) ?: return
        // As in offer.
        orWithoutRoom(call = { follow(outcome) }, failed = { isWakeLost = true })
    }

    /** Null also where there is no room: it is still in line then, and gets its place as soon as there is. */
    private fun leaveLineOrNull(caller: Offered.Waiting): Offered.Outcome? =
        orWithoutRoom(call = { queue.leaveLine(caller) }, failed = { null })

    /** Does what became of an entry asks for. */
    private fun follow(offered: Offered, isReplay: Boolean = false) {
        when (offered) {
            Offered.Outcome.DroppedAtEnd -> Unit
            Offered.Outcome.ForIdleWorker, is Offered.Waiting -> wake(isReplay)
            Offered.Outcome.Queued, Offered.Outcome.Dropped -> wakeIfDue(isReplay)
            Offered.Outcome.DroppedFirst -> {
                wakeIfDue(isReplay)
                host.lost(queueFull)
            }
        }
    }

    private fun tell(action: Action): Todo = follow(books.tell(action))

    /** Does what of [todo] is not the worker's, and returns what is. */
    private fun follow(todo: Todo): Todo {
        val left = if (todo is Todo.Watch) todo.then else todo
        // The worker must wake all the same, and does the most of it alone.
        if (todo is Todo.Watch) orWithoutRoom(call = { watch() }, failed = { isOwed = true })
        if (left == Todo.WakeWorker) wake()
        return left
    }

    /** Has the state give up at the deadline in force, unless what it is to give up on is over before. */
    private fun watch() {
        val mark = books.deadline ?: return
        val wait = books.watch(mark)
        if (wait.over.isCompleted) return
        val watching = scope.launch(dispatchers()) {
            waitInTask(wait.over, mark)
            books.end(wait)
            if (!wait.over.isCompleted) {
                val _ = tell(Action.DeadlinePassed)
                // Of a worker that died in a call: no log call gets here to wake another for a removed sink.
                if (isRemoved && isWakeLost) wakeOrNote()
            }
        }
        if (watching.isCancelled) isOwed = true
    }

    // The worker.

    /** Makes the calls into the sink that are due. One that finds another at it has that look once more. */
    private inner class Work : WatchedTask {
        @Volatile
        private var hasClaim = false

        // Whether another has a chance to get further, as it does not where there is no room for anything.
        @Volatile
        private var hasGoneOn = false

        override fun run() {
            if (!claimOrAsk()) return
            hasClaim = true
            try {
                do {
                    steps { hasGoneOn = true }
                } while (!isReleased())
                hasClaim = false
            } catch (e: Throwable) {
                // The one catch around all that the worker does.
                died()
                val _ = orWithoutRoom(call = { toHandler(e) }, failed = {})
            }
        }

        override fun died() {
            isWakeLost = true
            if (!hasClaim) return
            hasClaim = false
            hasDied = true
            claim.store(IDLE)
            // Once more: a call that saw this before may have woken a worker, which found the claim still taken.
            isWakeLost = true
            if (hasGoneOn) wakeOrNote()
        }
    }

    private fun claimOrAsk(): Boolean {
        while (true) {
            if (claim.compareAndSet(IDLE, RUNNING)) return true
            if (claim.load() == ASKED_AGAIN || claim.compareAndSet(RUNNING, ASKED_AGAIN)) return false
        }
    }

    /** Gives the claim back, unless someone asked to look once more. */
    private fun isReleased(): Boolean {
        if (claim.compareAndSet(RUNNING, IDLE)) return true
        claim.store(RUNNING)
        return false
    }

    /** Whether a call into the sink may still run, or one that broke off is still to be ended. */
    private val isInCall: Boolean
        get() = claim.load() != IDLE || inHand != null || hasDied

    /** Whether a worker is missing: its wake is known to be lost, or it did not come, or nobody goes on with a send. */
    private val isWakeDue: Boolean
        get() = isWorkerLost || isAlarmOverdue

    private val isWorkerLost: Boolean
        get() = isWakeLost || sending?.isBroken == true

    private val isAlarmOverdue: Boolean
        get() {
            val at = alarmAt
            return at != null && at.elapsedNow() > OVERDUE
        }

    private fun wakeIfDue(isReplay: Boolean) {
        // Without threads a worker comes only after the caller is done, so each call of a burst would read the clock,
        // which takes more than half as long as the call.
        val looksAtClock = hasThreads || ++callsSeen % CALLS_PER_LOOK == 0
        if (isWorkerLost || looksAtClock && isAlarmOverdue) wake(isReplay)
    }

    /** @param isReplay whether this runs under the logger's lock, as [offer] may. */
    private fun wake(isReplay: Boolean = false) {
        // Until the mark is set, as making one takes room too.
        isWakeLost = true
        orWithoutRoom(
            call = {
                alarmAt = TimeSource.Monotonic.markNow()
                // Before the task, so that a wake lost from here on is seen.
                isWakeLost = false
                // On a dispatcher of its own, as one that a full stack left halfway may run nothing any more.
                dispatchers().dispatch(EmptyCoroutineContext, Work())
            },
            failed = { thrown ->
                isWakeLost = true
                startFailed(thrown, isReplay)
            },
        )
    }

    /** Notes a wake that is lost here too, as on a full heap HotSpot can end [wake] with its `catch` not run. */
    private fun wakeOrNote() = orWithoutRoom(call = { wake() }, failed = { isWakeLost = true })

    /** Tells once that no worker could be started, as every log call tries again where no thread can be had. */
    private fun startFailed(thrown: Throwable, isReplay: Boolean) {
        val isFirst = !books.isStartFailing
        books.startFailed(thrown)
        // The flush or close that follows a replay tells of it.
        if (isReplay) isOwed = true else books.announce()
        if (isFirst) {
            val _ = toHandler(thrown)
        }
    }

    private fun toHandler(thrown: Throwable) =
        scope.coroutineContext[CoroutineExceptionHandler]?.handleException(EmptyCoroutineContext, thrown)

    /** Does all there is to do now. [goneOn] is called once the state took something. */
    private inline fun steps(goneOn: () -> Unit) {
        alarmAt = null
        val before = alarm
        alarm = null
        // One that goes off all the same only wakes once more.
        val _ = orWithoutRoom(call = { before?.cancel() }, failed = {})
        if (books.isStartFailing) books.started()
        var todo = takeUp()
        // Not for a close to be made again: where there is no room for that, the next call has to wake.
        if (todo != Todo.Ask && todo !is Todo.Close && todo != Todo.CloseAndEnd) goneOn()
        while (true) {
            calls.tellGivenUp()
            todo = when (val now = todo) {
                is Todo.Write -> make(now.call) ?: return
                is Todo.Close -> make(now.call) ?: return
                Todo.Sleep, Todo.End -> return
                is Todo.SleepUntil -> return wakeAt(now.mark)
                Todo.CloseAndEnd -> return calls.closeLetGo()
                Todo.Ask, Todo.Done, Todo.WakeWorker, Todo.Take, is Todo.Watch, is Todo.Lose, is Todo.LoseQueued ->
                    tell(Action.Ask)
            }
            goneOn()
        }
    }

    /** Goes on with a send that has ended, or ends the call the last worker died in. Returns what is left to do. */
    private fun takeUp(): Todo {
        val sent = sending
        if (sent != null) {
            if (sent.isBroken) sent.end(IllegalStateException("the send stopped"))
            if (!sent.hasEnded) {
                if (sent.isOut) return Todo.Ask
            } else {
                sending = null
                return goOn(sent.then(calls.sent(sent))) ?: Todo.Sleep
            }
        }
        sending = null
        if (inHand == null && !hasDied) return Todo.Ask
        val left = books.endBrokenCall()
        inHand = null
        hasDied = false
        return left
    }

    /** Makes [call] and returns what is left to do; null where the worker is to end, as a send goes on without it. */
    private fun make(call: Call): Todo? {
        inHand = call
        return goOn(calls.begin(call))
    }

    private fun goOn(from: Step): Todo? {
        val action = reportOf(from) ?: return null
        val next = tell(action)
        inHand = null
        // A retry without a pause would otherwise leave JS no turn for anything else.
        val hasFailed = action is Action.Returned && action.result.isError()
        if (hasThreads || !hasFailed || next != Todo.Ask) return next
        wake()
        return null
    }

    /** What came of a call that goes on [from] there; null where a send of it is under way. */
    private fun reportOf(from: Step): Action? {
        var step = from
        while (true) {
            step = when (val now = step) {
                is Step.Report -> return now.action
                is Step.Hand -> if (calls.isSuspending) {
                    sending = now
                    calls.send(now, scope, dispatchers()) { wakeOrNote() }
                    // Cancelled as it began: a log call that came before this cannot have seen it.
                    if (now.isBroken) now.end(IllegalStateException("the send stopped"))
                    if (!now.hasEnded) return null
                    sending = null
                    now.then(calls.sent(now))
                } else {
                    now.then(calls.hand(now))
                }
            }
        }
    }

    /** Has a worker look again at [mark], where nothing has one look before. */
    private fun wakeAt(mark: ComparableTimeMark) {
        alarmAt = mark
        // The backoff of a sink that fails for ever must not keep a program on Node running.
        val keepsRunning = books.isGathering || books.isAwaited
        // With a job of its own, as that of all the logger's tasks would keep one that never ends in memory.
        alarm = scope.launch(Job() + dispatchers(), CoroutineStart.UNDISPATCHED) {
            try {
                val left = -mark.elapsedNow()
                if (keepsRunning) delay(left) else withinLimit(left) { awaitCancellation() }
                wake()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // For the next log call or flush to wake.
                isWakeLost = true
            }
        }
    }

    // A flush or close on the calling thread, where no thread can wait.

    /**
     * Makes the next call into the sink here and returns its report; null where there is none to make now, or where
     * this is asked for from inside another step, whose call is still running. Throws where the stack is too full for a
     * call, before it begins one.
     */
    private fun stepHere(): Action? {
        requireStackRoom()
        if (!claim.compareAndSet(IDLE, RUNNING)) return null
        val wasLost = isWakeLost
        // Ahead, as on Wasm a full stack in the sink ends this with no catch: the next call then has a new worker.
        isWakeLost = true
        try {
            val report = stepAlone()
            isWakeLost = wasLost
            return report
        } finally {
            // Whoever asked meanwhile has thenWake look once more.
            claim.store(IDLE)
        }
    }

    private fun stepAlone(): Action? {
        val left = takeUp()
        calls.tellGivenUp()
        val call = callOf(left) ?: callOf(tell(Action.Ask)) ?: return null
        inHand = call
        return orWithoutRoom(
            call = {
                val report = checkNotNull(reportOf(calls.begin(call)))
                if (tell(report) == Todo.CloseAndEnd) calls.closeLetGo()
                inHand = null
                report
            },
            failed = { thrown ->
                // Whoever comes next makes it again, as the sink knows nothing of it.
                if (call is Call.Close && !call.isReached && thrown.isNoRoom) throw thrown
                // It stays in hand, for the next step to end it where this could not.
                diedHere(call, thrown)
            },
        )
    }

    private fun callOf(todo: Todo): Call? = when (todo) {
        is Todo.Write -> todo.call
        is Todo.Close -> todo.call
        else -> null
    }

    /**
     * Ends [call], which [thrown] ended outside of all that is caught in it, with what the sink answered, or as failed
     * where it did not, and returns its report.
     */
    private fun diedHere(call: Call, thrown: Throwable): Action {
        val error = SinkError.Dropped(Thrown(thrown))
        val result = call.result
        if (books.endBrokenCall(error) == Todo.CloseAndEnd) calls.closeLetGo()
        if (result == null) host.inside { host.failed(error, thrown) }
        return Action.Returned(call, result ?: Err(error), spread = 0.0)
    }

    private fun flushHere(begun: SinkBooks.Begun<FlushEnd>, by: TimeMark): FlushEnd {
        val answer = books.end(begun.wait)
        if (calls.isSuspending) return answer
        return thenWake {
            var hasFailed = false
            while (!books.isSettled(begun.target)) {
                val report = (if (by.hasPassedNow()) null else stepHere()) ?: return books.stillQueued(error = null)
                val isFailedAgain = hasFailed && books.isRetrying
                if (isFailedAgain) return books.stillQueued((report as? Action.Returned)?.result?.errorOrNull())
                hasFailed = books.isRetrying
                if (hasFailed) tryAgainNow()
            }
            FlushEnd.Settled
        }
    }

    private fun closeHere(begun: SinkBooks.Begun<EmptyResult<SinkError>>): EmptyResult<SinkError> {
        if (calls.isSuspending) {
            val end = books.end(begun.wait)
            // Nothing is left to write, and the worker makes a close still due.
            return if (end == Err(SinkError.TimedOut(0))) Ok(Unit) else end
        }
        return thenWake {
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
            books.end(begun.wait)
        }
    }

    /**
     * Has the worker look at what the [steps] on the calling thread left. Where one of them broke off, [isWakeLost] has
     * a new worker take over, which first ends the call that one was in.
     */
    private inline fun <T> thenWake(steps: () -> T): T {
        // Now rather than with the next log call, whose entry would come into the pause after the failure.
        afterThisTurn(::endStepLeft)
        try {
            return orWithoutRoom(
                call = steps,
                failed = { thrown ->
                    isWakeLost = true
                    isOwed = true
                    throw thrown
                },
            )
        } finally {
            wakeOrNote()
        }
    }

    /** Has a new worker end the call that a flush or close on the calling thread died in, if it did. */
    private fun endStepLeft() {
        // Not by the claim, which may be given back all the same: this one stepHere sets ahead and takes back last.
        if (!isWakeLost) return
        hasDied = true
        claim.store(IDLE)
        catchUp()
    }

    private fun tryAgainNow() {
        val _ = tell(Action.Hurry)
    }

    private fun <T : Any> asked(wait: SinkWait<T>, until: ComparableTimeMark, runHere: () -> T) =
        Asked(wait, until, waiter, runHere, end = { books.end(wait) })
}
