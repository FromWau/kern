package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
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
 * @param noRoom how many log calls had no room to queue their entry.
 */
internal class SinkBooks(
    private val queue: EntryQueue,
    private val onFailure: SinkFailure,
    private val batch: Int,
    private val tellsGivenUp: Boolean,
    private val sends: Boolean,
    private val gather: Duration,
    private val host: SinkHost,
    private val noRoom: NoRoomOfSink,
) {
    // Guards every field below. The queue has a lock of its own, for the log calls, which is only ever taken inside.
    private val lock = Lock()
    private var core = SinkCore()
    private val losses = Losses()
    private var failures = Failures()

    // The last call that was to be made again. Only of whoever makes the calls, one at a time.
    private var again: Call? = null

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

    // What has changed and nobody has begun to tell of, by the constants of News. An array, set in the same go as what
    // it tells of, so that a change is told of later where that finds no room.
    private val news = BooleanArray(News.COUNT)

    // How many of the entries that closes gave up on were reported.
    private var reportedClosed = 0L

    // Whether the end of the sink was reported, with all it lost. An entry of a log call that stood still for longer
    // than the removal took is lost after that, and shows in health alone.
    private var isEndReported = false

    // Made ahead, as every write looks for what the queue dropped.
    private val countDrops = object : CountDropped {
        override fun count(dropped: Gap, atEnd: Long) {
            val asFull = dropped.count - atEnd
            val hasFull = asFull > 0
            val news = news
            losses.countDropped(asFull, atEnd, dropped.from, dropped.to)
            news[News.HEALTH] = true
            if (hasFull) news[News.DROPS] = true
        }
    }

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

    // Numbers, as reading the entry of an enum is a call on JS, for which a full stack has no room.
    private object News {
        /** [health] does not show the latest. A write that changes nothing in it so makes no new one. */
        const val HEALTH = 0

        /** The queue dropped entries as it was full. */
        const val DROPS = 1
        const val STATE = 2

        /** The sink has died, or a close gave up on entries. */
        const val LOSS = 3
        const val END = 4

        /** A wait has its answer. */
        const val ANSWER = 5
        const val COUNT = 6
    }

    private class FailedStart(val error: SinkError, val since: Instant)

    val state: StateFlow<SinkState> = publishedState

    /** Counts what a full queue dropped first, so that what is read is the latest, where there is room for that. */
    val health: StateFlow<SinkHealth>
        get() {
            orWithoutRoom(call = { host.stepping { publishedHealth.update { healthNow } } }, failed = {})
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
        get() = lock.withLock { waits.any { it.answer == null } }

    /** Whether a close or a removal waits for the sink, for as long as its time goes on. */
    val isAwaited: Boolean
        get() = deadline != null

    /** When the close or the removal in force is over; null for none. */
    val deadline: ComparableTimeMark?
        get() = lock.withLock { core.deadline }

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
    fun tell(action: Action): Todo = telling { step(action) }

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
    private inline fun <T : Any> begin(choose: () -> Action, waitFor: (target: Long) -> SinkWait<T>): Begun<T> =
        telling {
            val target = queue.newest
            val wait = waitFor(target)
            waits += wait
            Begun(wait, target, step(choose()))
        }

    /**
     * Takes no entry from now on, has the rest written within [by] and the sink closed for good. The caller is to
     * [announce] what came of it. May be told again where it failed before.
     */
    fun remove(by: ComparableTimeMark) {
        lock.withLock {
            queue.refuse()
            // Told of though the state may show it already, as where this is told again.
            news[News.STATE] = true
            val _ = step(Action.Remove(by))
        }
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

    /** Has the losses count what [counts] has for this sink at [place] too, which is to replace [inForce]. */
    fun countIn(counts: NoRoomCounts, place: Int, inForce: NoRoomCounts) =
        lock.withLock { noRoom.follow(counts, place, inForce) }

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
    fun answered(call: Call, error: SinkError?, hasTaken: Boolean): Boolean = telling(upTo = News.DROPS) {
        val isCurrent = runningPhase?.call === call
        if (isCurrent) {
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
            if (failures !== before) news[News.HEALTH] = true
        }
        isCurrent
    }

    /** Has [call] write [kept] of its batch and counts [lost] of it. False where the call is not current any more. */
    fun transformed(call: Call.Write, kept: List<LogEntry>, lost: List<LogEntry>): Boolean =
        telling(upTo = News.HEALTH) {
            val isCurrent = runningPhase?.call === call
            if (isCurrent) losing(DropCause.OTHER, lost) { call.batch.transformedTo(kept) }
            isCurrent
        }

    /**
     * What the sink's next warning has to tell; null for nothing, or where [call] is not current any more. Null too for
     * a close that is made again, as it may have broken off in its warning.
     */
    fun toTell(call: Call): Gap? = lock.withLock {
        if (runningPhase?.call !== call || call is Call.Close && again === call) return null
        countDropped()
        losses.toTell()
    }

    /** Says that the warning about [gap] went into the sink. */
    fun told(gap: Gap) = lock.withLock { losses.written(gap) }

    /** Counts [count] entries that the sink took and then lost by itself. */
    fun lostBySink(count: Long, from: Instant, to: Instant) = telling(upTo = News.HEALTH) {
        losses.count(DropCause.OTHER, count, from, to)
        news[News.HEALTH] = true
    }

    /** Counts [entry] as lost to [error] though its write went well. A warning is written again instead. */
    fun lostAfterWrite(entry: LogEntry, error: SinkError) {
        val told = entry.fields[DROPPED_FIELD] as? Long
        telling(upTo = News.HEALTH) {
            if (entry.tag == INTERNAL_TAG && told != null) {
                losses.notWritten(told, entry.timestamp)
            } else {
                losses.count(DropCause.FAILED, listOf(entry))
            }
            failures = failures.copy(count = failures.count + 1, last = error)
            news[News.HEALTH] = true
        }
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

    /** Notes that no worker could be started because of [thrown], until [started]. For [tellHealth] to tell of. */
    fun startFailed(thrown: Throwable) = lock.withLock {
        failures = failures.copy(
            start = FailedStart(SinkError.Dropped(Thrown(thrown)), failures.start?.since ?: now()),
        )
        news[News.HEALTH] = true
    }

    /** Has [health] show what is new, which may run code of the app's. */
    fun tellHealth() = telling(upTo = News.HEALTH) {}

    fun started() = telling(upTo = News.HEALTH) {
        if (failures.start != null) {
            failures = failures.copy(start = null)
            news[News.HEALTH] = true
        }
    }

    /**
     * Ends a call that nobody makes any more, as whoever did died in it, as failed with what it threw, which [failed]
     * then gets, or with [error] where that is not known, but for the entries the sink had answered for. Returns what
     * is left to do, [Todo.Ask] for no such call, and once the call itself where it is not [Call.isMade]. Only for
     * whoever makes the calls, while making none: anyone else could end one that has just begun.
     */
    fun endBrokenCall(
        failed: (error: SinkError, thrown: Throwable) -> Unit = { _, _ -> },
        error: () -> SinkError.Dropped,
    ): Todo {
        val call = lock.withLock {
            when (val phase = core.phase) {
                is Phase.Calling -> phase.call
                is Phase.Dead.LetGo -> phase.call
                is Phase.Between, is Phase.Retrying, is Phase.Dead.Closed, is Phase.Dead.Unclosed -> null
            }
        } ?: return Todo.Ask
        if (!call.isMade[0] && again !== call && isCurrent(call)) {
            again = call
            return when (call) {
                is Call.Write -> Todo.Write(call)
                is Call.Close -> Todo.Close(call)
            }
        }
        val thrown = call.thrown[0] as? Throwable
        val broken = thrown?.let { SinkError.Dropped(Thrown(it)) } ?: error()
        val batch = (call as? Call.Write)?.batch
        val notTaken = batch?.notTaken()
        val failure = when {
            notTaken == null || notTaken.size == batch.size -> broken
            notTaken.isEmpty() -> null
            // None that it took may go out again.
            else -> SinkError.Rejected(broken.error, notTaken)
        }
        val isNew = answered(call, failure, hasTaken = failure != broken)
        if (isNew && failure != null && thrown != null) failed(failure, thrown)
        val result = resultOf(failure)
        val isUnmade = call is Call.Close && !call.isMade[0]
        return tell(if (isUnmade) Action.Unmade(call, result) else Action.Returned(call, result, spread = 0.0))
    }

    /** A wait that began, with what is left to do for it and the newest entry it is for. */
    class Begun<T : Any>(val wait: SinkWait<T>, val target: Long, val todo: Todo)

    // Everything below runs under lock, but for what tells the host or updates a flow.

    /** Moves the sink on by [action]. What there is to tell of that is left for [announce]. */
    private fun step(action: Action): Todo {
        countDropped()
        var watched: ComparableTimeMark? = null
        var todo = move(action)
        while (true) {
            todo = when (val now = todo) {
                Todo.Take -> take()
                // One that was queued since the state looked does not wake a worker that is not asleep yet.
                Todo.Sleep -> if (core.phase is Phase.Between && !queue.isIdle()) move(Action.Ask) else break
                is Todo.Watch -> now.then.also { watched = now.mark }
                else -> break
            }
        }
        // One answered before is told of by whoever answered it, once that has told of the news before it.
        waits.forEach { if (it.answer == null && it.isAnsweredBy(action)) news[News.ANSWER] = true }
        return watched?.let { Todo.Watch(it, todo) } ?: todo
    }

    /**
     * The state after [action], with the entries that loses counted. Where this breaks off nothing has changed but what
     * is counted already, and the same action may be told again.
     */
    private fun move(action: Action): Todo {
        val next = next(core, action, onFailure, viewOfQueue(), TimeSource.Monotonic.markNow())
        val following = next.core
        val lost = next.todo as? Todo.Lose
        val afterLost = if (lost == null) next.todo else lost.then
        val lostQueued = afterLost as? Todo.LoseQueued
        if (lostQueued != null) loseQueued(lostQueued.cause, following.order)
        val todo = if (lostQueued == null) afterLost else lostQueued.then
        val hasNewState = shown(following) != shown(core)
        val hasEnded = core.phase !is Phase.Dead && following.phase is Phase.Dead
        val allGivenUp = if (lost != null && tellsGivenUp) givenUp + lost.entries else givenUp
        val news = news
        val batch = core.batchInHand
        losing(lost?.cause ?: DropCause.OTHER, lost?.entries.orEmpty()) {
            if (batch != null && batch !== following.batchInHand) queue.settle(batch)
        }
        // Plain fields from the count on, as nothing may fail once one of them has changed.
        givenUp = allGivenUp
        core = following
        if (hasNewState) news[News.STATE] = true
        if (hasEnded) {
            news[News.LOSS] = true
            news[News.END] = true
        }
        return todo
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
        // Only a sink that gathers looks at the queue again for this.
        val oldest = if (gather.isPositive()) queue.view.oldest else null
        if (strandedBatch == null && oldest != null && isToGather(oldest)) {
            val end = gatherEnd ?: (TimeSource.Monotonic.markNow() + gather)
            gatherEnd = end
            if (end.hasNotPassedNow() && queue.isGathering(batch)) return Todo.SleepUntil(end)
        }
        gatherEnd = null
        val taken = strandedBatch ?: queue.take(batch)
        return move(taken?.let(Action::Took) ?: Action.Ask)
    }

    private fun isToGather(oldest: Long): Boolean = core.order == Order.None && oldest > urgentUpTo

    private fun loseQueued(cause: DropCause, order: Order) {
        strandedBatch?.let { batch -> losing(cause, batch.entries) { queue.settle(batch) } }
        if (order is Order.Remove && cause == DropCause.CLOSED) {
            // With the log calls that wait for room, which nobody makes room for any more.
            val _ = queue.end()
            countDropped()
        } else {
            queue.drain(
                object : CountLost {
                    override fun count(entries: List<LogEntry>) = losing(cause, entries) {}
                },
            )
        }
        gatherEnd = null
    }

    /**
     * Counts [entries] as lost to [cause] once [leave] has taken them from where they were, in one go: where [leave]
     * throws they are still there and not counted, and nothing after it may fail.
     */
    private inline fun losing(cause: DropCause, entries: List<LogEntry>, leave: () -> Unit) {
        val news = news
        val counts = losses.byCause
        val place = cause.ordinal
        val count = losses.with(cause, entries)
        val hasLost = entries.isNotEmpty()
        val isOfClose = hasLost && cause == DropCause.CLOSED
        leave()
        counts[place] = count
        if (hasLost) news[News.HEALTH] = true
        if (isOfClose) news[News.LOSS] = true
    }

    /** Counts what the queue dropped by itself and the log calls that had no room. */
    private fun countDropped() {
        queue.takeDropped(countDrops)
        val calls = noRoom.total
        if (calls != countedNoRoom) {
            // Fewer than before where a thread that was stopped while it added one wrote back an old value.
            if (calls > countedNoRoom) {
                val now = now()
                losses.count(DropCause.NO_ROOM, (calls - countedNoRoom).toLong(), now, now)
                news[News.HEALTH] = true
            }
            countedNoRoom = calls
        }
    }

    /**
     * What to report of the entries that a close gave up on since the last report, or of all that a sink lost whose
     * removal just ended; null for nothing.
     */
    private fun lossToReport(): LossReport? {
        val phase = core.phase
        val inAll = losses.total
        val closed = losses[DropCause.CLOSED]
        val dropped = closed - reportedClosed
        val report = when {
            isEndReported -> null
            phase is Phase.Dead.LetGo -> LossReport(
                LoggerReport.Loss.Abandoned(inAll),
                "was let go of in a ${nameOf(phase.call)} that does not return: ${entries(inAll)} lost",
            )
            phase is Phase.Dead.Unclosed -> LossReport(
                LoggerReport.Loss.Abandoned(inAll),
                "was let go of as its close could not be called: ${entries(inAll)} lost",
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
        isEndReported = phase is Phase.Dead
        reportedClosed = closed
        return report
    }

    private fun nameOf(call: Call): String = when (call) {
        is Call.Close -> if (sends && !call.isMade[0]) "send" else "close"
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
            look = { said ->
                when (val phase = core.phase) {
                    is Phase.Between.Closed -> if (queue.isSettled(target)) orDropped(phase.result) else null
                    is Phase.Dead.Closed -> orDropped(phase.result)
                    is Phase.Dead.Unclosed -> orDropped(phase.result)
                    is Phase.Dead.LetGo -> Err(SinkError.TimedOut(dropped()))
                    Phase.Between.Idle ->
                        if (said is Action.Unmade && queue.isSettled(target)) orDropped(said.result) else null
                    is Phase.Calling, is Phase.Retrying -> null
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

    /** Says what came of the actions told since this last ran, which may run code of the app's. */
    fun announce() = telling {}

    /**
     * Runs [change] under the lock and then tells, without it, of the news there is by then, up to [upTo] of [News].
     * What this finds no room to tell of stays to be told.
     */
    private inline fun <T> telling(upTo: Int = News.ANSWER, change: () -> T): T {
        val news = news
        var found: BooleanArray? = null
        return orWithoutRoom(
            call = {
                // Found in the same go, so that nobody else tells of the answer to a wait while this tells of the rest.
                val result = lock.withLock { change().also { found = takeNews(upTo) } }
                val toTell = found
                if (toTell != null) tellOf(toTell)
                result
            },
            failed = { thrown ->
                val untold = found
                if (untold != null) for (what in 0..<News.COUNT) if (untold[what]) news[what] = true
                throw thrown
            },
        )
    }

    /** The [news] up to [upTo], for the caller to tell of; null for none. */
    private fun takeNews(upTo: Int): BooleanArray? {
        val news = news
        var taken: BooleanArray? = null
        for (what in 0..upTo) {
            if (news[what]) {
                val all = taken ?: BooleanArray(News.COUNT).also { taken = it }
                all[what] = true
                news[what] = false
            }
        }
        return taken
    }

    // An update that another thread overtakes looks again, so neither flow goes back to something older.
    private fun tellOf(found: BooleanArray) {
        found.telling(News.HEALTH) { host.stepping { publishedHealth.update { healthNow } } }
        found.telling(News.STATE) { host.stepping { publishedState.update { lock.withLock { shown(core) } } } }
        found.telling(News.DROPS) { host.dropped() }
        found.telling(News.LOSS) { lock.withLock { lossToReport() }?.let(host::lost) }
        found.telling(News.END) { host.ended() }
        found.telling(News.ANSWER) {
            val answered = lock.withLock { waits.filter { it.answer != null } }
            answered.forEach { val _ = it.over.complete() }
            lock.withLock { waits -= answered.toSet() }
        }
    }

    /** Runs [tell] if [what] is among these, which it leaves once that is told. */
    private inline fun BooleanArray.telling(what: Int, tell: () -> Unit) {
        if (!this[what]) return
        tell()
        this[what] = false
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
    is Phase.Dead.LetGo, is Phase.Dead.Unclosed -> SinkState.Done.Abandoned
    is Phase.Between, is Phase.Calling, is Phase.Retrying ->
        if (core.order is Order.Remove) SinkState.Draining else SinkState.Active
}
