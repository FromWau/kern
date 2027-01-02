package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.errorOrNull
import kotlin.concurrent.Volatile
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
 * @param noRoom tells whether log calls had no room to queue their entry.
 */
internal class SinkBooks(
    private val queue: EntryQueue,
    private val onFailure: SinkFailure,
    private val batch: Int,
    private val tellsGivenUp: Boolean,
    private val sends: Boolean,
    private val gather: Duration,
    private val host: SinkHost,
    private val noRoom: NoRoomMarks,
) {
    // Guards every field below. The queue has a lock of its own, for the log calls, which is only ever taken inside.
    private val lock = Lock()
    private var core = SinkCore()
    private val losses = Losses()
    private var failures = Failures()

    // Whether it was noted that the count broke, which whatever broke it had no room to do.
    private var isBreakSeen = false

    // What a BatchSink failed on and is not handed again, until its worker says so to it between two calls.
    private var givenUp = emptyList<LogEntry>()

    // The newest entry a flush waits for or waited for: up to it nothing gathers.
    private var urgentUpTo = 0L

    // Until when the oldest entry waits for more to be written with it; null while none does.
    private var gatherEnd: ComparableTimeMark? = null

    private val waits = mutableListOf<SinkWait<*>>()

    // The throws reported so far, by what threw.
    private val reportedThrows = mutableMapOf<ThrowSource, MutableSet<String>>()

    // Whether something has changed that nobody has begun to tell of. Set ahead of a change that can break off, as to
    // tell of nothing new does no harm.
    @Volatile
    private var isUntold = false

    // How many of the entries that a full queue dropped, and that closes gave up on, were reported.
    private var reportedFull = 0L
    private var reportedClosed = 0L

    // Whether the end of the sink was reported, with all it lost. An entry of a log call that stood still for longer
    // than the removal took is lost after that, and shows in health alone.
    private var isEndReported = false

    // Made ahead, as a class that is first needed on a full heap stays broken.
    private val countDrops = CountDropped { dropped, atEnd ->
        isUntold = true
        losses.count(DropCause.QUEUE_FULL, dropped.count - atEnd, dropped.from, dropped.to)
        losses.count(DropCause.CLOSED, atEnd, dropped.from, dropped.to)
    }

    // Only to load these for the same reason: a log call, a flush, and the end of a removed sink that hangs need them.
    @Suppress("unused")
    private val loadedAhead: List<Any> = listOf(
        Offered.Outcome.Queued,
        Todo.Done,
        FlushEnd.Settled,
        Flushed.FullyWritten,
        Action.DeadlinePassed,
        SinkState.Done.Abandoned,
    )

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

    /** Whether there is something for [announce] to tell of. */
    val hasNews: Boolean
        get() = isUntold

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
        flushWait(queue, target, running = runningPhase?.call)
    }

    /**
     * Has what is queued written within [by] and the sink closed, and gives what waits for that. A sink that is removed
     * does both by itself, in the time its removal has.
     */
    fun close(by: ComparableTimeMark): Begun<EmptyResult<SinkError>> =
        begin({ if (core.order is Order.Remove) Action.Hurry else Action.Close(by) }) { target ->
            countDropped()
            closeWait(queue, losses, target)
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
            isUntold = true
            val _ = step(Action.Remove(by))
        }
    }

    /** Waits until [mark] is no longer when the sink gives up. */
    fun watch(mark: ComparableTimeMark): SinkWait<Unit> {
        val wait = SinkWait(
            look = { _, core -> if (core.phase !is Phase.Dead && core.deadline == mark) null else Unit },
            soFar = {},
        )
        val isOver = lock.withLock { wait.isAnsweredBy(said = null, core).also { if (!it) waits += wait } }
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

    /** Looks from now on for log calls without room at the level of the severity [leastSevere] and above. */
    fun lookForNoRoomFrom(leastSevere: Int) = lock.withLock {
        // Those so far, at the levels of before.
        noRoom.look { noteNoRoom() }
        noRoom.leastSevere = leastSevere
    }

    fun isSettled(target: Long): Boolean = queue.isSettled(target)

    fun stillQueued(error: SinkError?): FlushEnd = queue.stillQueued(error)

    /** Whether [call] is what the sink does now. What comes of any other call changes nothing. */
    fun isCurrent(call: Call): Boolean = lock.withLock { runningPhase?.call === call }

    /**
     * Notes how the sink answered a part of [call]: with [error], or null for none, after it took entries where
     * [hasTaken]. False where the call is not current any more.
     */
    fun answered(call: Call, error: SinkError?, hasTaken: Boolean): Boolean = telling {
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
            if (failures !== before) isUntold = true
        }
        isCurrent
    }

    /** Has [call] write [kept] of its batch and counts [lost] of it. False where the call is not current any more. */
    fun transformed(call: Call.Write, kept: List<LogEntry>, lost: List<LogEntry>): Boolean =
        telling {
            val isCurrent = runningPhase?.call === call
            if (isCurrent) losing(DropCause.OTHER, lost) { call.batch.transformedTo(kept) }
            isCurrent
        }

    /** What the sink's next warning has to tell; null for nothing, or where [call] is not current any more. */
    fun toTell(call: Call): Untold? = lock.withLock {
        if (runningPhase?.call !== call) return null
        countDropped()
        losses.toTell(isCountBroken)
    }

    /** Says that the warning about [untold] went into the sink. */
    fun told(untold: Untold) = lock.withLock { losses.written(untold) }

    /** Counts [count] entries that the sink took and then lost by itself. */
    fun lostBySink(count: Long, from: Instant, to: Instant) = telling {
        isUntold = true
        losses.counting { losses.count(DropCause.OTHER, count, from, to) }
    }

    /** Counts [entry] as lost to [error] though its write went well. A warning is written again instead. */
    fun lostAfterWrite(entry: LogEntry, error: SinkError) {
        val told = entry.fields[DROPPED_FIELD] as? Long
        val toldNoRoom = entry.fields[NO_ROOM_FIELD] as? Boolean ?: false
        telling {
            if (entry.tag == INTERNAL_TAG && (told != null || toldNoRoom)) {
                losses.notWritten(told, toldNoRoom, entry.timestamp)
            } else {
                losing(DropCause.FAILED, listOf(entry)) {}
            }
            failures = failures.copy(count = failures.count + 1, last = error)
            isUntold = true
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

    /** Notes that no worker could be started because of [thrown], until [started]. For [announce] to tell of. */
    fun startFailed(thrown: Throwable) = lock.withLock {
        failures = failures.copy(
            start = FailedStart(SinkError.Dropped(Thrown(thrown)), failures.start?.since ?: now()),
        )
        isUntold = true
    }

    fun started() = telling {
        if (failures.start != null) {
            failures = failures.copy(start = null)
            isUntold = true
        }
    }

    /**
     * Ends a call that nobody makes any more, as whoever did died in it, with its [Call.result], or as failed with
     * [known] or a general error where there is none. The host hears of what the sink threw, maybe a second time, as
     * nobody knows whether it broke off before or after that was told. Returns what is left to do: [Todo.Ask] for no
     * such call. A close that did not get to the sink's own is made again for as long as it has time, and once the sink
     * was let go of too. Only for whoever makes the calls, while making none: anyone else could end one that has just
     * begun.
     */
    // With no lambda, whose class would first be loaded here: one that a full heap has no room for stays broken.
    fun endBrokenCall(known: SinkError.Dropped? = null): Todo {
        val call = lock.withLock {
            when (val phase = core.phase) {
                is Phase.Calling -> phase.call
                is Phase.Dead.LetGo -> phase.call
                is Phase.Between, is Phase.Retrying, is Phase.Dead.Closed -> null
            }
        } ?: return Todo.Ask
        if (known == null && call is Call.Close && !call.isReached && isCurrent(call)) return Todo.Close(call)
        val result = call.result
        val failure = if (result == null) {
            known ?: SinkError.Dropped(Thrown(IllegalStateException("the sink's worker stopped during the call")))
        } else {
            answerFor(call, result)
        }
        if (result == null && call is Call.Write && call.batch.isTransformed) {
            lock.withLock {
                call.batch.mayBeWritten = true
                // The sink was let go of in the meantime, with the batch counted as lost.
                if (core.phase is Phase.Dead.LetGo) losses.isCountBroken = true
            }
        }
        val hasTaken = failure == null || failure is SinkError.Rejected && failure.entries != null
        val thrown = ((failure as? SinkError.Dropped)?.error as? Thrown)?.throwable
        val isNew = answered(call, failure, hasTaken)
        if (isNew && result != null && failure != null && thrown != null) {
            // What cannot be told is in the health all the same.
            orWithoutRoom(call = { host.inside { host.failed(failure, thrown) } }, failed = {})
        }
        val left = tell(Action.Returned(call, resultOf(failure), spread = 0.0))
        // Let go of before its close got to the sink's own, which nobody else calls any more.
        return if (call is Call.Close && !call.isReached && isLetGo) Todo.CloseAndEnd else left
    }

    /** The error in [result] as far as it is about the entries of [call]; null for none. */
    private fun answerFor(call: Call, result: EmptyResult<SinkError>): SinkError? {
        val error = result.errorOrNull()
        if (call !is Call.Write) return error
        val answer = error.answerTo(call.batch.entries)
        // One that names nothing but the warning that went with them.
        val isOfWarning = answer is SinkError.Rejected && answer.entries?.isEmpty() == true
        return if (isOfWarning) null else answer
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
        waits.forEach { if (it.answer == null && it.isAnsweredBy(action, core)) isUntold = true }
        return watched?.let { Todo.Watch(it, todo) } ?: todo
    }

    /**
     * The state after [action], with the entries that loses counted. Where this breaks off the state is as before, and
     * the same action may be told again.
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
        val batch = core.batchInHand
        // Only here, as a retry may yet write it.
        if (lost != null && batch?.mayBeWritten == true) losses.isCountBroken = true
        losing(lost?.cause ?: DropCause.OTHER, lost?.entries.orEmpty()) {
            if (batch != null && batch !== following.batchInHand) queue.settle(batch)
            // Plain fields from here on, as nothing may fail once one of them has changed.
            givenUp = allGivenUp
            core = following
        }
        if (hasNewState || hasEnded) isUntold = true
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
            isUntold = true
            queue.drain { entries -> losses.count(cause, entries) }
        }
        gatherEnd = null
    }

    /** Counts [entries] as lost to [cause] and has [leave] take them from where they were. */
    private inline fun losing(cause: DropCause, entries: List<LogEntry>, leave: () -> Unit) {
        // Without a count to break, as a full stack can end what most steps have to do here too.
        if (entries.isEmpty()) return leave()
        isUntold = true
        losses.counting {
            losses.count(cause, entries)
            leave()
        }
    }

    /** Whether nobody can say any more how many entries were lost. */
    private val isCountBroken: Boolean
        get() = queue.isCountBroken || losses.isCountBroken

    /** Counts what the queue dropped by itself, and notes that log calls had no room or that a count broke. */
    private fun countDropped() {
        queue.takeDropped(countDrops)
        // Looked at while a removal goes on, as the log call that lets it begin may yet say that it had no room.
        if (core.phase !is Phase.Dead) noRoom.look { noteNoRoom() }
        if (isCountBroken && !isBreakSeen) {
            noteNoRoom()
            isBreakSeen = true
        }
    }

    private fun noteNoRoom() {
        losses.noteNoRoom()
        isUntold = true
    }

    /**
     * What to report of the entries that a close gave up on since the last report, or of all that a sink lost whose
     * removal just ended; null for nothing.
     */
    private fun lossToReport(): LossReport? {
        val phase = core.phase
        val isBroken = isCountBroken
        val closed = losses[DropCause.CLOSED]
        val dropped = closed - reportedClosed
        val report = when {
            isEndReported -> null
            phase is Phase.Dead -> lossAtEnd(
                phase,
                inAll = losses.total.takeUnless { isBroken },
                hadNoRoom = losses.hadNoRoom || isBroken,
                sends,
            )
            // Told of as the removal ends.
            dropped == 0L || core.order is Order.Remove -> null
            // A failing sink has been reported for its failure already.
            failures.since != null -> null
            else -> lossOfClose(dropped.takeUnless { isBroken })
        }
        isEndReported = phase is Phase.Dead
        reportedClosed = closed
        return report
    }

    private fun madeHealth(): SinkHealth {
        val start = failures.start
        return SinkHealth(
            losses.toMap().takeUnless { isCountBroken },
            failures.count,
            failingSince = failures.since ?: start?.since,
            lastError = start?.error ?: failures.last,
            hadNoRoom = losses.hadNoRoom || isCountBroken,
        )
    }

    /** Says what came of the actions told since this last ran, which may run code of the app's. */
    fun announce() = telling {}

    /**
     * Runs [change] under the lock and then tells, without it, of all that is new by then. Where this finds no room for
     * that, whoever comes next tells of all of it again.
     */
    private inline fun <T> telling(change: () -> T): T {
        var hasNews = false
        return orWithoutRoom(
            call = {
                val result = lock.withLock {
                    change().also {
                        hasNews = isUntold
                        isUntold = false
                    }
                }
                if (hasNews) tell()
                result
            },
            failed = { thrown ->
                if (hasNews) isUntold = true
                throw thrown
            },
        )
    }

    /** Tells of what the state is now, the answer to a wait last: whoever waited finds all the rest told of. */
    private fun tell() {
        // An update that another thread overtakes looks again, so neither flow goes back to something older.
        host.stepping {
            publishedHealth.update { healthNow }
            publishedState.update { lock.withLock { shown(core) } }
        }
        if (lock.withLock { hasNewDrops() }) host.dropped()
        tellLoss()
        val answered = lock.withLock { waits.filter { it.answer != null } }
        if (answered.isEmpty()) return
        answered.forEach { val _ = it.over.complete() }
        lock.withLock { waits -= answered.toSet() }
    }

    /** Tells of the loss to report and after that of the end, both by whoever comes first once the sink is dead. */
    private fun tellLoss() {
        var isLast = false
        orWithoutRoom(
            call = {
                val loss = lock.withLock {
                    val wasReported = isEndReported
                    lossToReport().also { isLast = isEndReported && !wasReported }
                }
                loss?.let(host::lost)
                if (isLast) host.ended()
            },
            failed = { thrown ->
                // For the next to tell of both.
                if (isLast) isEndReported = false
                throw thrown
            },
        )
    }

    private fun hasNewDrops(): Boolean {
        val dropped = losses[DropCause.QUEUE_FULL]
        return (dropped > reportedFull).also { reportedFull = dropped }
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
