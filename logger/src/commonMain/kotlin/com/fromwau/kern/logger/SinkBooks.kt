package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.errorOrNull
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Instant
import kotlin.time.TimeSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * All that is known of one sink: its [SinkCore], what waits in [queue], what it lost and how its calls went, under one
 * lock. It carries out what a [Todo] asks of those and calls neither the sink nor any code of the app's.
 *
 * @param batch the most entries of one write.
 * @param tellsGivenUp whether the sink is told what it is not handed again, by whoever calls [takeGivenUp].
 * @param sends whether the sink suspends in its calls, which it then knows as sends.
 * @param gather how long entries wait for more to be written with them.
 * @param noRoom how many log calls had no room to queue their entry, counted without a lock.
 */
internal class SinkBooks(
    private val queue: EntryQueue,
    private val onFailure: SinkFailure,
    private val batch: Int,
    private val tellsGivenUp: Boolean,
    private val sends: Boolean,
    private val gather: Duration,
    private val host: SinkHost,
    private val noRoom: () -> Int,
) {
    // Guards every field below. The queue has a lock of its own, for the log calls, which is only ever taken inside.
    private val lock = Lock()
    private var core = SinkCore()
    private val losses = Losses()
    private var failures = Failures()

    // How many of noRoom the losses count already: noRoom itself is never set back, as log calls add to it meanwhile.
    private var countedNoRoom = 0

    // What a BatchSink failed on and is not handed again, until its worker says so to it between two calls.
    private var givenUp = emptyList<LogEntry>()

    // The newest entry a flush waits for or waited for: up to it nothing gathers.
    private var urgentUpTo = 0L

    // Until when the oldest entry waits for more to be written with it; null while none does.
    private var gatherEnd: ComparableTimeMark? = null

    private val waits = mutableListOf<SinkWait<*>>()

    // The throws reported so far, by what threw.
    private val reportedThrows = mutableMapOf<ThrowSource, MutableSet<String>>()

    // Whether health does not show the latest yet, so that a write that changes nothing in it makes no new one.
    private var isHealthStale = false

    // Whether the queue dropped entries that the host was not told of yet, which is never called under the lock.
    private var hasNewDrops = false

    private val publishedHealth = MutableStateFlow(SinkHealth())
    private val publishedState = MutableStateFlow<SinkState>(SinkState.Active)

    /** How the sink's calls went. */
    private data class Failures(
        val count: Long = 0,
        val since: Instant? = null,
        val last: SinkError? = null,
        /** Whether the sink ever rejected a call: it may reject a warning too, which must not cost it entries. */
        val hasRejected: Boolean = false,
        /** Why no worker could be started, and since when, until one runs. */
        val start: FailedStart? = null,
    )

    private class FailedStart(val error: SinkError, val since: Instant)

    val state: StateFlow<SinkState> = publishedState

    /** Counts what a full queue dropped first, so that what is read is the latest. */
    val health: StateFlow<SinkHealth>
        get() {
            host.stepping { publishedHealth.update { currentHealth() } }
            return publishedHealth
        }

    /** What [state] shows a moment later, for the logger itself. */
    val stateNow: SinkState
        get() = lock.withLock { shown(core) }

    val isDead: Boolean
        get() = lock.withLock { core.phase is Phase.Dead }

    /** Whether the sink was let go of in a call, which may still run. */
    val isLetGo: Boolean
        get() = lock.withLock { core.phase is Phase.Dead.LetGo }

    /** Whether a batch waits to be written again. */
    val isRetrying: Boolean
        get() = lock.withLock { core.phase is Phase.Retrying }

    val isGathering: Boolean
        get() = lock.withLock { gatherEnd != null }

    val hasRejected: Boolean
        get() = lock.withLock { failures.hasRejected }

    val busyFor: Duration?
        get() = lock.withLock { runningPhase?.since?.elapsedNow() }

    /** What [health] shows a moment later, for the logger itself, which reads none of its own flows. */
    val healthNow: SinkHealth
        get() = lock.withLock {
            countDropped()
            madeHealth()
        }

    /** How many entries were lost to the sink's own doing after it took them, or to its transform. */
    val lostInside: Long
        get() = lock.withLock { losses[DropCause.OTHER] }

    /** Whether [batch] is being written, or waits to be written again. */
    fun isInHand(batch: Batch): Boolean = lock.withLock { core.batchInHand === batch }

    /** Whether a flush, a close or a deadline waits for the sink. */
    val isWaitedFor: Boolean
        get() = lock.withLock { waits.isNotEmpty() }

    /** Whether a close or a removal waits for the sink, for as long as its time goes on. */
    val isAwaited: Boolean
        get() = lock.withLock { core.deadline != null }

    /** Whether the time of a close or a removal is over. */
    val isOutOfTime: Boolean
        get() = lock.withLock {
            when (val order = core.order) {
                Order.None -> false
                is Order.Close -> order.by.hasPassedNow()
                is Order.Remove -> order.by.hasPassedNow()
            }
        }

    private val runningPhase: Phase.Calling?
        get() = core.phase as? Phase.Calling

    /**
     * Moves the sink on by [action] and does all that asks of the queue and the counters. Returns what is left to do,
     * a [Todo.Watch] at most once and outermost; never [Todo.Take], [Todo.Lose] or [Todo.LoseQueued].
     */
    fun tell(action: Action): Todo {
        val step = lock.withLock { step(action) }
        announce(step)
        return step.todo
    }

    /** Has what is queued written at once, a retry included, and gives what waits for that. */
    fun flush(): Begun<FlushEnd> = begin({ Action.Hurry }) { target ->
        urgentUpTo = target
        flushed(target, running = runningPhase?.call)
    }

    /**
     * Has what is queued written within [by] and the sink closed, and gives what waits for that. A sink that is removed
     * does both by itself, in the time its removal has.
     */
    fun close(by: ComparableTimeMark): Begun<EmptyResult<SinkError>> =
        begin({ if (core.order is Order.Remove) Action.Hurry else Action.Close(by) }) { target ->
            countDropped()
            closed(target, droppedBefore = losses[DropCause.CLOSED])
        }

    /** Says what [choose] picks and has [waitFor] wait for what comes of it, given the position of the newest entry. */
    private inline fun <T : Any> begin(choose: () -> Action, waitFor: (target: Long) -> SinkWait<T>): Begun<T> {
        val begun = lock.withLock {
            val target = queue.newest
            val wait = waitFor(target)
            waits += wait
            Begun(wait, target, step(choose()))
        }
        announce(begun.step)
        return begun
    }

    /**
     * Takes no entry from now on, has the rest written within [by] and the sink closed for good. The caller is to
     * [announce] what came of it. May be told again where it failed before.
     */
    fun remove(by: ComparableTimeMark): Step = lock.withLock {
        queue.refuse()
        step(Action.Remove(by), isNews = true)
    }

    /** Waits until [mark] is no longer when the sink gives up. */
    fun watch(mark: ComparableTimeMark): SinkWait<Unit> {
        val wait = SinkWait(
            look = { _ -> if (core.phase !is Phase.Dead && core.deadline == mark) null else Unit },
            soFar = {},
        )
        val isOver = lock.withLock { wait.isAnsweredBy(said = null).also { if (!it) waits += wait } }
        if (isOver) {
            val _ = wait.over.complete()
        }
        return wait
    }

    /** The answer of [wait], which waits no more. */
    fun <T : Any> end(wait: SinkWait<T>): T = lock.withLock {
        val _ = waits.remove(wait)
        countDropped()
        wait.end()
    }

    fun isSettled(target: Long): Boolean = queue.isSettled(target)

    fun stillQueued(error: SinkError?): FlushEnd {
        val count = queue.size
        return FlushEnd.StillQueued(if (error == null) Pending.TimedOut(count) else Pending.GaveUp(count, error))
    }

    /** Whether [call] is what the sink does now. What comes of any other call changes nothing. */
    fun isCurrent(call: Call): Boolean = lock.withLock { runningPhase?.call === call }

    /**
     * Notes how the sink answered a part of [call]: with [error], or null for none, after it took entries where
     * [hasTaken]. False where the call is not current any more.
     */
    fun answered(call: Call, error: SinkError?, hasTaken: Boolean): Boolean {
        val isCurrent = lock.withLock {
            if (runningPhase?.call !== call) return@withLock false
            // Before the host hears of a write, which ends what it knows of older drops.
            countDropped()
            val before = failures
            if (error != null) {
                failures = before.copy(
                    count = before.count + 1,
                    since = before.since ?: now(),
                    last = error,
                    hasRejected = before.hasRejected || error is SinkError.Rejected,
                )
            }
            if (hasTaken && failures.since != null) failures = failures.copy(since = null)
            if (failures !== before) isHealthStale = true
            true
        }
        publishHealth()
        tellDrops()
        return isCurrent
    }

    /** Has [call] write [kept] of its batch and counts [lost] of it. False where the call is not current any more. */
    fun transformed(call: Call.Write, kept: List<LogEntry>, lost: List<LogEntry>): Boolean {
        val isCurrent = lock.withLock {
            if (runningPhase?.call !== call) return@withLock false
            count(DropCause.OTHER, lost)
            call.batch.transformedTo(kept)
            true
        }
        publishHealth()
        return isCurrent
    }

    /** What the sink's next warning has to tell; null for nothing, or where [call] is not current any more. */
    fun toTell(call: Call): Gap? = lock.withLock {
        if (runningPhase?.call !== call) return null
        countDropped()
        losses.toTell()
    }

    /** Says that the warning about [gap] went into the sink. */
    fun told(gap: Gap) = lock.withLock { losses.written(gap) }

    /** Counts [count] entries that the sink took and then lost by itself. */
    fun lostBySink(count: Long, from: Instant, to: Instant) {
        lock.withLock {
            losses.count(DropCause.OTHER, count, from, to)
            isHealthStale = true
        }
        publishHealth()
    }

    /** Counts [entry] as lost to [error] though its write went well. A warning is written again instead. */
    fun lostAfterWrite(entry: LogEntry, error: SinkError) {
        val told = entry.fields[DROPPED_FIELD] as? Long
        lock.withLock {
            if (entry.tag == INTERNAL_TAG && told != null) {
                losses.notWritten(told, entry.timestamp)
            } else {
                losses.count(DropCause.FAILED, listOf(entry))
            }
            failures = failures.copy(count = failures.count + 1, last = error)
            isHealthStale = true
        }
        publishHealth()
    }

    /** Whether [source] threw nothing of the class of [thrown] for [key] before, and not too much else. */
    fun isFirstThrow(source: ThrowSource, key: String, thrown: Throwable): Boolean = lock.withLock {
        val reported = reportedThrows.getOrPut(source) { mutableSetOf() }
        reported.size < MAX_THROW_REPORTS && reported.add("$key ${thrown::class}")
    }

    /** What the sink is to be told it is not handed again. */
    fun takeGivenUp(): List<LogEntry> = lock.withLock { givenUp.also { givenUp = emptyList() } }

    /** Whether the last worker could not start. */
    val isStartFailing: Boolean
        get() = lock.withLock { failures.start != null }

    /** Shows that no worker could be started because of [thrown], until [started]. */
    fun startFailed(thrown: Throwable) {
        lock.withLock {
            failures = failures.copy(
                start = FailedStart(SinkError.Dropped(Thrown(thrown)), failures.start?.since ?: now()),
            )
            isHealthStale = true
        }
        publishHealth()
    }

    fun started() {
        lock.withLock {
            if (failures.start == null) return
            failures = failures.copy(start = null)
            isHealthStale = true
        }
        publishHealth()
    }

    /**
     * Ends a call that nobody makes any more, as whoever did died in it, as failed with [error], but for the entries
     * the sink had answered for. Returns what is left to do, [Todo.Ask] for no such call. Only for whoever makes the
     * calls, while making none: anyone else could end one that has just begun.
     */
    fun endBrokenCall(error: () -> SinkError.Dropped): Todo {
        val call = lock.withLock {
            when (val phase = core.phase) {
                is Phase.Calling -> phase.call
                is Phase.Dead.LetGo -> phase.call
                is Phase.Between, is Phase.Retrying, is Phase.Dead.Closed -> null
            }
        } ?: return Todo.Ask
        val broken = error()
        val batch = (call as? Call.Write)?.batch
        val notTaken = batch?.notTaken()
        val failed = when {
            notTaken == null || notTaken.size == batch.size -> broken
            notTaken.isEmpty() -> null
            // None that it took may go out again.
            else -> SinkError.Rejected(broken.error, notTaken)
        }
        val _ = answered(call, failed, hasTaken = failed != broken)
        return tell(Action.Returned(call, if (failed == null) Ok(Unit) else Err(failed), spread = 0.0))
    }

    /** A wait that began, with what is left to do for it and the newest entry it is for. */
    class Begun<T : Any>(val wait: SinkWait<T>, val target: Long, val step: Step)

    // Everything below runs under lock, but for currentHealth, publishHealth and announce.

    /** What came of an action: all that is to be done and said of it once the lock is given back. */
    class Step(
        val todo: Todo,
        val answered: List<SinkWait<*>>,
        val loss: LossReport?,
        val hasNewState: Boolean,
        val hasEnded: Boolean,
        val isHealthStale: Boolean,
    )

    /** @param isNews whether to tell of the state though it did not change just now. */
    private fun step(action: Action, isNews: Boolean = false): Step {
        countDropped()
        val before = core
        val droppedBefore = losses[DropCause.CLOSED]
        var watched: ComparableTimeMark? = null
        var todo = move(action)
        while (true) {
            todo = when (val now = todo) {
                Todo.Take -> take()
                // One that was queued since the state looked does not wake a worker that is not asleep yet.
                Todo.Sleep -> if (core.phase is Phase.Between && !queue.isIdle()) move(Action.Ask) else break
                is Todo.Watch -> now.then.also { watched = now.mark }
                is Todo.Lose -> {
                    count(now.cause, now.entries)
                    if (tellsGivenUp) givenUp += now.entries
                    now.then
                }
                is Todo.LoseQueued -> now.then.also { loseQueued(now.cause) }
                else -> break
            }
        }
        val answered = waits.filter { it.isAnsweredBy(action) }
        waits -= answered.toSet()
        return Step(
            todo = watched?.let { Todo.Watch(it, todo) } ?: todo,
            answered,
            loss = lossOf(dropped = losses[DropCause.CLOSED] - droppedBefore, before.phase),
            hasNewState = isNews || shown(core) != shown(before),
            hasEnded = before.phase !is Phase.Dead && core.phase is Phase.Dead,
            isHealthStale,
        )
    }

    private fun move(action: Action): Todo {
        val next = next(core, action, onFailure, viewOfQueue(), TimeSource.Monotonic.markNow())
        val before = core.batchInHand
        core = next.core
        if (before != null && before !== core.batchInHand) queue.settle(before)
        return next.todo
    }

    /** A batch that left the queue as there was no room to go on with it, so that nothing has it in hand. */
    private val strandedBatch: Batch?
        get() = queue.unsettledBatch?.takeIf { it !== core.batchInHand }

    /** What waits, a [strandedBatch] included, which is older than all of the queue. */
    private fun viewOfQueue(): QueueView {
        val view = queue.view
        return strandedBatch?.let { view.copy(oldest = it.firstPosition) } ?: view
    }

    private fun take(): Todo {
        val oldest = queue.view.oldest
        if (strandedBatch == null && oldest != null && isToGather(oldest)) {
            val end = gatherEnd ?: (TimeSource.Monotonic.markNow() + gather)
            gatherEnd = end
            if (end.hasNotPassedNow() && queue.isGathering(batch)) return Todo.SleepUntil(end)
        }
        gatherEnd = null
        val taken = strandedBatch ?: queue.take(batch)
        return move(taken?.let(Action::Took) ?: Action.Ask)
    }

    private fun isToGather(oldest: Long): Boolean =
        gather.isPositive() && core.order == Order.None && oldest > urgentUpTo

    private fun loseQueued(cause: DropCause) {
        strandedBatch?.let {
            count(cause, it.entries)
            queue.settle(it)
        }
        if (core.order is Order.Remove && cause == DropCause.CLOSED) {
            // With the log calls that wait for room, which nobody makes room for any more.
            val _ = queue.end()
            countDropped()
        } else {
            queue.drain { count(cause, it) }
        }
    }

    private fun count(cause: DropCause, entries: List<LogEntry>) {
        if (entries.isEmpty()) return
        losses.count(cause, entries)
        isHealthStale = true
    }

    /** Counts what the queue dropped by itself and the log calls that had no room. */
    private fun countDropped() {
        queue.takeDropped()?.let { dropped ->
            val refused = queue.takenAtEnd
            losses.count(DropCause.QUEUE_FULL, dropped.count - refused, dropped.from, dropped.to)
            losses.count(DropCause.CLOSED, refused, dropped.from, dropped.to)
            isHealthStale = true
            if (dropped.count > refused) hasNewDrops = true
        }
        val calls = noRoom()
        if (calls != countedNoRoom) {
            // Fewer than before where a thread that was stopped while it added one wrote back an old value.
            if (calls > countedNoRoom) {
                val now = now()
                losses.count(DropCause.NO_ROOM, (calls - countedNoRoom).toLong(), now, now)
                isHealthStale = true
            }
            countedNoRoom = calls
        }
    }

    /**
     * What to report of [dropped] entries that a close just gave up on, or of all that a sink lost whose removal just
     * ended; null for nothing.
     */
    private fun lossOf(dropped: Long, before: Phase): LossReport? {
        val phase = core.phase
        val inAll = losses.total
        return when {
            before is Phase.Dead -> null
            phase is Phase.Dead.LetGo -> LossReport(
                LoggerReport.Loss.Abandoned(inAll),
                "was let go of in a ${nameOf(phase.call)} that does not return: ${entries(inAll)} lost",
            )
            phase is Phase.Dead.Closed && inAll > 0 -> LossReport(
                LoggerReport.Loss.Removed(inAll),
                "was removed and closed: ${entries(inAll)} lost in all",
            )
            // Told of as the removal ends.
            dropped == 0L || core.order is Order.Remove -> null
            // A failing sink has been reported for its failure already.
            failures.since != null -> null
            else -> LossReport(
                LoggerReport.Loss.CloseTimedOut(dropped),
                "dropped ${entries(dropped)}: a close ran out of time",
            )
        }
    }

    private fun nameOf(call: Call): String = when (call) {
        is Call.Close -> if (sends) "send" else "close"
        is Call.Write -> if (!call.batch.isTransformed) "transform" else if (sends) "send" else "write"
    }

    /** Waits for the entries up to [target], or for a write under Retry to fail that began after [running]. */
    private fun flushed(target: Long, running: Call?): SinkWait<FlushEnd> = SinkWait(
        look = { said ->
            val failed = (said as? Action.Returned)?.takeIf { core.phase is Phase.Retrying && it.call !== running }
            when {
                queue.isSettled(target) -> FlushEnd.Settled
                failed != null -> stillQueued(failed.result.errorOrNull())
                else -> null
            }
        },
        soFar = { stillQueued(error = null) },
    )

    /** Waits for a close behind the entries up to [target], when closes had given up on [droppedBefore] in all. */
    private fun closed(target: Long, droppedBefore: Long): SinkWait<EmptyResult<SinkError>> {
        fun dropped() = (losses[DropCause.CLOSED] - droppedBefore).toInt()

        fun orDropped(result: EmptyResult<SinkError>): EmptyResult<SinkError> =
            if (dropped() > 0) Err(SinkError.TimedOut(dropped())) else result

        return SinkWait(
            look = {
                when (val phase = core.phase) {
                    is Phase.Between.Closed -> if (queue.isSettled(target)) orDropped(phase.result) else null
                    is Phase.Dead.Closed -> orDropped(phase.result)
                    is Phase.Dead.LetGo -> Err(SinkError.TimedOut(dropped()))
                    Phase.Between.Idle, is Phase.Calling, is Phase.Retrying -> null
                }
            },
            soFar = { Err(SinkError.TimedOut(dropped() + queue.size)) },
        )
    }

    private fun madeHealth(): SinkHealth {
        val start = failures.start
        return SinkHealth(
            losses.toMap(),
            failures.count,
            failingSince = failures.since ?: start?.since,
            lastError = start?.error ?: failures.last,
        )
    }

    private fun currentHealth(): SinkHealth = lock.withLock {
        countDropped()
        isHealthStale = false
        madeHealth()
    }

    private fun publishHealth() {
        if (lock.withLock { isHealthStale }) host.stepping { publishedHealth.update { currentHealth() } }
    }

    private fun tellDrops() {
        if (lock.withLock { hasNewDrops.also { hasNewDrops = false } }) host.dropped()
    }

    /** Says what came of [step], which may run code of the app's. */
    fun announce(step: Step) {
        // An update that another thread overtakes looks again, so neither flow goes back to something older.
        if (step.isHealthStale) host.stepping { publishedHealth.update { currentHealth() } }
        if (step.hasNewState) host.stepping { publishedState.update { lock.withLock { shown(core) } } }
        tellDrops()
        step.loss?.let(host::lost)
        if (step.hasEnded) host.ended()
        step.answered.forEach { val _ = it.over.complete() }
    }
}

private val SinkCore.batchInHand: Batch?
    get() = when (phase) {
        is Phase.Calling.Writing -> phase.call.batch
        is Phase.Retrying -> phase.batch
        is Phase.Calling.Closing, is Phase.Between, is Phase.Dead -> null
    }

private fun shown(core: SinkCore): SinkState = when (core.phase) {
    is Phase.Dead.Closed -> SinkState.Done.Closed
    is Phase.Dead.LetGo -> SinkState.Done.Abandoned
    is Phase.Between, is Phase.Calling, is Phase.Retrying ->
        if (core.order is Order.Remove) SinkState.Draining else SinkState.Active
}
