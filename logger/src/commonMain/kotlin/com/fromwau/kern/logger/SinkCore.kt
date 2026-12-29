package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.errorOrNull
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** How long the `close()` of a removed sink may take when it begins with the time of the removal over. */
internal val LATE_CLOSE_GRACE: Duration = 1.seconds

/**
 * All that decides what happens to one sink next, replaced whole by [next] under the sink's lock. Every mark in it
 * is of the time source the `now` of [next] comes from.
 *
 * @param order what the sink was told to do beyond writing what is logged.
 * @param dropsUntil until when a sink under [SinkFailure.Drop] loses what it is to write without a call; null if no
 *   write failed yet. Not a [Phase], as it outlasts a close.
 */
internal data class SinkCore(
    val phase: Phase = Phase.Between.Idle,
    val order: Order = Order.None,
    val dropsUntil: ComparableTimeMark? = null,
)

/** What a sink is doing. */
internal sealed interface Phase {
    /** No call runs and no batch is in hand. */
    sealed interface Between : Phase {
        /** Open, or never written to. */
        data object Idle : Between

        /** Closed with [result], and nothing written since: a further close gets that result without a call. */
        data class Closed(val result: EmptyResult<SinkError>) : Between
    }

    /** [call] runs, begun at [since], and no other may begin. */
    sealed interface Calling : Phase {
        val call: Call
        val since: ComparableTimeMark

        /**
         * @param isHurried whether a flush, a close or a removal came since it began, so a retry does not wait.
         * @param before what the sink goes back to where nothing was written after all.
         */
        data class Writing(
            override val call: Call.Write,
            override val since: ComparableTimeMark,
            val isHurried: Boolean = false,
            val before: Between = Between.Idle,
        ) : Calling

        data class Closing(
            override val call: Call.Close,
            override val since: ComparableTimeMark,
        ) : Calling
    }

    /** [batch] failed under [SinkFailure.Retry], [failures] times in a row, and is written again at [until]. */
    data class Retrying(
        val batch: Batch,
        val until: ComparableTimeMark,
        val failures: Int,
    ) : Phase

    /** Removed and done: the state never changes again. */
    sealed interface Dead : Phase {
        data class Closed(val result: EmptyResult<SinkError>) : Dead

        /** The sink's own close could not be called, which [result] says why. */
        data class Unclosed(val result: EmptyResult<SinkError>) : Dead

        /** The time of the removal, or of a close that began after it, ended during [call], which may still run. */
        data class LetGo(val call: Call) : Dead
    }
}

/** One call into the sink, known by its identity: a retry of the same batch is another call. */
internal sealed interface Call {
    /**
     * One element: whether the call counts as failed where it breaks off, and is not made again. A write from when a
     * worker begins to make it, or a flush or close on a full stack has handed the sink its batch. A close from when
     * the sink's own close is called, and not only the write of a warning before it.
     */
    val isMade: BooleanArray

    /**
     * One element: what the last thing asked of the sink for this threw, noted before anything that may find no room.
     * Of any type, as code in JS can throw what is no [Throwable].
     */
    val thrown: Array<Any?>

    /** @param failures how many tries of [batch] failed in a row before this one. */
    class Write(val batch: Batch, val failures: Int) : Call {
        override val isMade: BooleanArray = BooleanArray(1)
        override val thrown: Array<Any?> = arrayOfNulls(1)
    }

    class Close : Call {
        override val isMade: BooleanArray = BooleanArray(1)
        override val thrown: Array<Any?> = arrayOfNulls(1)
    }
}

/** What a sink was told to do beyond writing what is logged. */
internal sealed interface Order {
    data object None : Order

    /** To write the entries up to the position [upTo] and then close. What is left at [by] is lost. */
    data class Close(val by: ComparableTimeMark, val upTo: Long) : Order

    /**
     * To write all it holds and then close for good. It takes no new entries. What is left at [by] is lost, and the
     * sink let go of in a call that still runs, but a close that began no sooner has [LATE_CLOSE_GRACE].
     */
    data class Remove(val by: ComparableTimeMark) : Order
}

/** What happened to a sink. */
internal sealed interface Action {
    /** The sink's worker, or a caller that runs its steps on JS and Wasm, asks what to do. */
    data object Ask : Action

    /** The answer to [Todo.Take], in the same hold of the sink's lock: until then no state tells of [batch]. */
    data class Took(val batch: Batch) : Action

    /**
     * [call] ended with [result], a throw included. A [SinkError.Rejected] has gone through [answerTo], so that
     * reading its entries runs none of the app's code.
     *
     * @param spread a random number from 0 to 1, for [pauseAfter].
     */
    data class Returned(
        val call: Call,
        val result: EmptyResult<SinkError>,
        val spread: Double,
    ) : Action

    /**
     * [call] ended without a call into the sink: its transform left nothing to write, or the time to write was over,
     * and then what its batch holds is lost.
     */
    data class Skipped(val call: Call.Write) : Action

    /** [call] ended with [result] before the sink's own close was called, and is not made again. */
    data class Unmade(val call: Call.Close, val result: EmptyResult<SinkError>) : Action

    /** A flush waits for the sink, so a retry is due at once. */
    data object Hurry : Action

    /** A close is asked for, which gives up at [by]. */
    data class Close(val by: ComparableTimeMark) : Action

    /** The sink left the config, and is let go of at [by]. */
    data class Remove(val by: ComparableTimeMark) : Action

    /** The mark of a [Todo.Watch] is reached. One that came too early or for nothing does no harm. */
    data object DeadlinePassed : Action
}

/**
 * What whoever called [next] does now, once the new state is stored. Each time a deadline is set a [Watch] says so,
 * so following these is enough for a removed sink to end up [Phase.Dead].
 */
internal sealed interface Todo {
    /** Nothing. */
    data object Done : Todo

    /** Have the worker [Action.Ask]. */
    data object WakeWorker : Todo

    /** Say [Action.Ask], after a look at whatever else is to be done between two calls into the sink. */
    data object Ask : Todo

    /**
     * Take the oldest batch from the queue and say [Action.Took], or [Action.Ask] again if none is left. All in the
     * hold of the sink's lock that gave this, so that no other action comes between.
     */
    data object Take : Todo

    /** Make [call] and say [Action.Returned], or [Action.Skipped] where nothing was left to write. */
    data class Write(val call: Call.Write) : Todo

    /** Make [call] and say [Action.Returned]. */
    data class Close(val call: Call.Close) : Todo

    /** Sleep until woken. */
    data object Sleep : Todo

    /** Sleep until [mark] or until woken, then [Action.Ask]. */
    data class SleepUntil(val mark: ComparableTimeMark) : Todo

    /** Have [Action.DeadlinePassed] said at [mark], whatever the worker hangs in then, and go on with [then]. */
    data class Watch(val mark: ComparableTimeMark, val then: Todo) : Todo

    /** Count [entries], which the sink may have been handed and is not handed again, as lost to [cause]. */
    data class Lose(
        val entries: List<LogEntry>,
        val cause: DropCause,
        val then: Todo,
    ) : Todo

    /** Take all that waits out of the queue and count it as lost to [cause]. */
    data class LoseQueued(val cause: DropCause, val then: Todo) : Todo

    /** End the worker: the sink is dead, or the report is of a call the state has left. */
    data object End : Todo

    /** Close the sink, whatever comes of it, and end the worker: the sink was let go of in a write that is now over. */
    data object CloseAndEnd : Todo
}

/**
 * What waits in a sink's queue, without a batch taken from it.
 *
 * @param oldest the position of the oldest entry waiting; null when none waits.
 * @param newest the position of the newest entry ever queued.
 */
internal data class QueueView(val oldest: Long?, val newest: Long)

/** The state after an [Action], and what its caller does about it. */
internal data class Next(val core: SinkCore, val todo: Todo)

/**
 * The state that follows [core] on [action], for a sink that does with a failed write what [onFailure] says. Pure, so
 * every order of actions is a plain test. Only [Action.Ask] and [Action.Took] begin a call.
 */
internal fun next(
    core: SinkCore,
    action: Action,
    onFailure: SinkFailure,
    queue: QueueView,
    now: ComparableTimeMark,
): Next = when (action) {
    Action.Ask -> core.goOn(queue, now)
    is Action.Took -> core.begin(Call.Write(action.batch, failures = 0), now)
    is Action.Returned -> core.returned(action, onFailure, now)
    is Action.Skipped -> core.skipped(action.call)
    is Action.Unmade -> core.unmade(action, queue)
    Action.Hurry -> core.hurried(now).let { Next(it, it.wakeUp(queue)) }
    is Action.Close -> core.close(action.by, queue, now)
    is Action.Remove -> core.remove(action.by, queue, now)
    Action.DeadlinePassed -> core.deadlinePassed(queue, now)
}

// What the worker does next.

private fun SinkCore.goOn(queue: QueueView, now: ComparableTimeMark): Next = when (phase) {
    is Phase.Dead -> Next(this, Todo.End)
    is Phase.Calling -> Next(this, Todo.Sleep)
    is Phase.Retrying -> when {
        isOver(now) ->
            copy(phase = Phase.Between.Idle).goOn(queue, now).losing(phase.batch.entries, DropCause.CLOSED)
        now >= phase.until -> begin(Call.Write(phase.batch, phase.failures), now)
        else -> Next(this, Todo.SleepUntil(minOf(phase.until, deadline ?: phase.until)))
    }
    is Phase.Between -> {
        val hasDue = queue.oldest != null && (order == Order.None || order.covers(queue.oldest))
        when {
            hasDue && isOver(now) -> goOn(queue.emptied(), now).losingQueued(DropCause.CLOSED)
            hasDue && dropsUntil != null && now < dropsUntil ->
                goOn(queue.emptied(), now).losingQueued(DropCause.FAILED)
            hasDue -> Next(this, Todo.Take)
            order == Order.None -> Next(this, Todo.Sleep)
            phase !is Phase.Between.Closed -> beginClose(now)
            order is Order.Remove -> Next(copy(phase = Phase.Dead.Closed(phase.result)), Todo.End)
            else -> copy(order = Order.None).goOn(queue, now)
        }
    }
}

private fun SinkCore.begin(call: Call.Write, now: ComparableTimeMark): Next =
    Next(
        copy(phase = Phase.Calling.Writing(call, now, before = phase as? Phase.Between ?: Phase.Between.Idle)),
        Todo.Write(call),
    )

private fun SinkCore.beginClose(now: ComparableTimeMark): Next {
    val call = Call.Close()
    val next = Next(copy(phase = Phase.Calling.Closing(call, now)), Todo.Close(call))
    // The watch for the removal itself may be over already.
    return if (order is Order.Remove && isOver(now)) next.watching() else next
}

private fun SinkCore.returned(
    action: Action.Returned,
    onFailure: SinkFailure,
    now: ComparableTimeMark,
): Next = when {
    phase is Phase.Calling.Writing && phase.call === action.call -> wrote(phase, action, onFailure, now)
    phase is Phase.Calling.Closing && phase.call === action.call ->
        Next(copy(phase = Phase.Between.Closed(action.result)), Todo.Ask)
    else -> returnedLate(action.call)
}

private fun SinkCore.skipped(call: Call.Write): Next =
    if (phase is Phase.Calling.Writing && phase.call === call) {
        val left = call.batch.entries
        // With entries left it was late, after a warning that the sink wrote and that needs a close again.
        Next(copy(phase = if (left.isEmpty()) phase.before else Phase.Between.Idle), Todo.Ask)
            .losing(left, DropCause.CLOSED)
    } else {
        returnedLate(call)
    }

/** Leaves the sink open, for a later close to call its own, but a removed one with nothing left to write as it is. */
private fun SinkCore.unmade(action: Action.Unmade, queue: QueueView): Next = when {
    phase !is Phase.Calling.Closing || phase.call !== action.call -> returnedLate(action.call)
    queue.oldest != null && order.covers(queue.oldest) -> Next(copy(phase = Phase.Between.Idle), Todo.Ask)
    order is Order.Remove -> Next(copy(phase = Phase.Dead.Unclosed(action.result)), Todo.End)
    else -> Next(copy(phase = Phase.Between.Idle, order = Order.None), Todo.Ask)
}

/** What whoever made [call] does once the state has left it. */
private fun SinkCore.returnedLate(call: Call): Next {
    val wasLetGoOf = phase is Phase.Dead.LetGo && phase.call === call
    return Next(this, if (wasLetGoOf && call is Call.Write) Todo.CloseAndEnd else Todo.End)
}

private fun SinkCore.wrote(
    writing: Phase.Calling.Writing,
    action: Action.Returned,
    onFailure: SinkFailure,
    now: ComparableTimeMark,
): Next {
    val idle = copy(phase = Phase.Between.Idle)
    val entries = writing.call.batch.entries
    val error = action.result.errorOrNull() ?: return Next(idle, Todo.Ask)
    if (error is SinkError.Rejected) {
        val refused = error.entries?.let { named -> entries.filter { it.isIn(named) } } ?: entries
        return Next(idle, Todo.Ask).losing(refused, DropCause.REJECTED)
    }
    return when (onFailure) {
        is SinkFailure.Drop ->
            Next(idle.copy(dropsUntil = now + onFailure.backoff), Todo.Ask).losing(entries, DropCause.FAILED)
        is SinkFailure.Retry -> {
            // A close or a removal has only so much time, so the pause does not grow during one.
            val failures = if (order == Order.None) writing.call.failures else 0
            val retrying = Phase.Retrying(
                writing.call.batch,
                until = now + onFailure.pauseAfter(failures, action.spread),
                failures + 1,
            )
            Next(copy(phase = if (writing.isHurried) retrying.hurried(now) else retrying), Todo.Ask)
        }
    }
}

// What anyone else asks of the sink.

private fun SinkCore.hurried(now: ComparableTimeMark): SinkCore = when (phase) {
    is Phase.Calling.Writing -> copy(phase = phase.copy(isHurried = true))
    is Phase.Retrying -> copy(phase = phase.hurried(now))
    is Phase.Calling.Closing, is Phase.Between, is Phase.Dead -> this
}

private fun Phase.Retrying.hurried(now: ComparableTimeMark): Phase.Retrying = copy(until = now, failures = 0)

private fun SinkCore.close(by: ComparableTimeMark, queue: QueueView, now: ComparableTimeMark): Next {
    val isClosed = phase is Phase.Between.Closed && queue.oldest == null
    if (isClosed || phase is Phase.Dead || order is Order.Remove) return Next(this, Todo.Done)
    // A close still waiting gives up for this one too, but one whose time was over leaves it its own.
    val earlier = deadline?.takeUnless { isOver(now) } ?: by
    return copy(order = Order.Close(minOf(by, earlier), upTo = queue.newest)).hurried(now).ordered(queue, now)
}

private fun SinkCore.remove(by: ComparableTimeMark, queue: QueueView, now: ComparableTimeMark): Next {
    if (phase is Phase.Dead || order is Order.Remove) return Next(this, Todo.Done)
    return copy(order = Order.Remove(by)).hurried(now).ordered(queue, now)
}

/** Has the worker carry out a new [order], or gives up at once where it came without time. */
private fun SinkCore.ordered(queue: QueueView, now: ComparableTimeMark): Next = when {
    isOver(now) -> giveUp(queue)
    phase is Phase.Calling -> Next(this, Todo.Done).watching()
    else -> Next(this, Todo.WakeWorker).watching()
}

private fun SinkCore.deadlinePassed(queue: QueueView, now: ComparableTimeMark): Next = when {
    phase is Phase.Dead || order == Order.None -> Next(this, Todo.Done)
    isOver(now) -> giveUp(queue)
    else -> Next(this, Todo.Done).watching()
}

/** Loses what an [order] that is out of time covers. A call that runs is left to a close, but not to a removal. */
private fun SinkCore.giveUp(queue: QueueView): Next {
    val next = when (phase) {
        is Phase.Calling if order is Order.Remove -> Next(copy(phase = Phase.Dead.LetGo(phase.call)), Todo.Done)
        is Phase.Calling, is Phase.Dead -> Next(this, Todo.Done)
        is Phase.Retrying -> Next(copy(phase = Phase.Between.Idle), Todo.WakeWorker)
        is Phase.Between -> Next(this, Todo.WakeWorker)
    }
    val hasQueued = queue.oldest != null && order.covers(queue.oldest)
    val inHand = when (phase) {
        is Phase.Retrying -> phase.batch.entries
        is Phase.Calling.Writing if order is Order.Remove -> phase.call.batch.entries
        is Phase.Calling, is Phase.Between, is Phase.Dead -> emptyList()
    }
    return (if (hasQueued) next.losingQueued(DropCause.CLOSED) else next).losing(inHand, DropCause.CLOSED)
}

/** When [giveUp] is due; null without an [order]. */
internal val SinkCore.deadline: ComparableTimeMark?
    get() = when (order) {
        Order.None -> null
        is Order.Close -> order.by
        is Order.Remove ->
            if (phase is Phase.Calling.Closing && phase.since >= order.by) phase.since + LATE_CLOSE_GRACE else order.by
    }

private fun SinkCore.isOver(now: ComparableTimeMark): Boolean = deadline.let { it != null && now >= it }

/** Whether the entry at [position] is to be written before this is carried out, and lost if it is not in time. */
private fun Order.covers(position: Long): Boolean = when (this) {
    Order.None -> false
    is Order.Close -> position <= upTo
    is Order.Remove -> true
}

private fun SinkCore.wakeUp(queue: QueueView): Todo = when (phase) {
    is Phase.Retrying -> Todo.WakeWorker
    is Phase.Between -> if (queue.oldest == null) Todo.Done else Todo.WakeWorker
    is Phase.Calling, is Phase.Dead -> Todo.Done
}

private fun QueueView.emptied(): QueueView = copy(oldest = null)

private fun Next.watching(): Next = core.deadline?.let { copy(todo = Todo.Watch(it, todo)) } ?: this

private fun Next.losing(entries: List<LogEntry>, cause: DropCause): Next =
    if (entries.isEmpty()) this else copy(todo = Todo.Lose(entries, cause, todo))

private fun Next.losingQueued(cause: DropCause): Next = copy(todo = Todo.LoseQueued(cause, todo))
