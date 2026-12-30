package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.errorOrNull
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * How long a close still waits for a sink's own close once its time has run out, so an idle sink is closed cleanly
 * even by a close that waits for nothing.
 */
internal val CLOSE_GRACE: Duration = 250.milliseconds

/** How a flush of one sink ended. */
internal sealed interface FlushEnd {
    /** All that was queued before it is written or lost. */
    data object Settled : FlushEnd

    data class StillQueued(val pending: Pending) : FlushEnd
}

/**
 * Something that waits for a sink to get to a state. Its functions and [answer] are guarded by the sink's lock.
 *
 * @param look the answer once the state gives one, given what was just said of the sink and its core since; null until
 *   then.
 * @param soFar the answer where the time is over first.
 */
internal class SinkWait<T : Any>(
    val look: (said: Action?, core: SinkCore) -> T?,
    val soFar: () -> T,
) {
    /** Null until there is one, and never changed after. */
    var answer: T? = null
        private set

    /** Completed after the sink's lock is given back, once there is an [answer]. */
    val over: CompletableJob = Job()

    /** Whether there is an [answer] now that [said] was said and led to [core]. */
    fun isAnsweredBy(said: Action?, core: SinkCore): Boolean {
        if (answer == null) answer = look(said, core)
        return answer != null
    }

    fun end(): T = answer ?: soFar().also { answer = it }
}

/** Waits for the entries up to [target], or for a write under Retry to fail that began after [running]. */
internal fun flushWait(queue: EntryQueue, target: Long, running: Call?): SinkWait<FlushEnd> = SinkWait(
    look = { said, core ->
        val failed = (said as? Action.Returned)?.takeIf { core.phase is Phase.Retrying && it.call !== running }
        when {
            queue.isSettled(target) -> FlushEnd.Settled
            failed != null -> queue.stillQueued(failed.result.errorOrNull())
            else -> null
        }
    },
    soFar = { queue.stillQueued(error = null) },
)

internal fun EntryQueue.stillQueued(error: SinkError?): FlushEnd {
    val count = size
    return FlushEnd.StillQueued(if (error == null) Pending.TimedOut(count) else Pending.GaveUp(count, error))
}

/** Waits for a close behind the entries up to [target], and tells of what closes give up on from now on. */
internal fun closeWait(queue: EntryQueue, losses: Losses, target: Long): SinkWait<EmptyResult<SinkError>> {
    val droppedBefore = losses[DropCause.CLOSED]

    fun dropped() = (losses[DropCause.CLOSED] - droppedBefore).toInt()

    fun orDropped(result: EmptyResult<SinkError>): EmptyResult<SinkError> =
        if (dropped() > 0) Err(SinkError.TimedOut(dropped())) else result

    return SinkWait(
        look = { said, core ->
            when (val phase = core.phase) {
                // A removed one is about to be closed for good, and only then has its last state.
                is Phase.Between.Closed ->
                    if (core.order !is Order.Remove && queue.isSettled(target)) orDropped(phase.result) else null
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

/**
 * A flush or close asked of a sink, which goes on whether or not anyone waits for it. To be ended by [await] or
 * [block], as the sink keeps it until then or until it has an answer.
 *
 * @param until when the wait ends at the latest.
 * @param waiter ends the wait of a caller that suspends, on a thread that all of them share.
 * @param runHere does the sink's steps on this thread where none can wait.
 * @param end the answer there is, or the one so far.
 */
internal class Asked<T : Any>(
    private val wait: SinkWait<T>,
    private val until: ComparableTimeMark,
    private val waiter: Waiter,
    private val runHere: () -> T,
    private val end: () -> T,
) {
    /** The answer; null where the stack or the memory was too full to wait for it. */
    suspend fun await(): T? {
        try {
            if (!wait.over.isCompleted) {
                if (hasThreads) {
                    waiter.awaitEnded(wait.over, until)
                } else {
                    // Not on the caller's dispatcher, whose clock may be another, as in a test.
                    withContext(sinkDispatcher()) { withTimeoutOrNull(-until.elapsedNow()) { wait.over.join() } }
                }
            }
            return endWaited()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return null
        } finally {
            // For a cancelled caller too, or the sink would keep the wait.
            val _ = end()
        }
    }

    /** Ends the wait of a caller that has no use for the answer. */
    fun cancel() {
        val _ = end()
    }

    /** As [await], on this thread. */
    fun block(): T? = orWithoutRoom(
        call = {
            if (hasThreads) {
                if (!wait.over.isCompleted) parkUntilEnded(until, wait.over)
                endWaited()
            } else {
                runHere()
            }
        },
        failed = {
            // Where there is no room for this either, the sink lets go of the wait once it has an answer.
            orWithoutRoom(call = { val _ = end() }, failed = {})
            null
        },
    )

    /** Where a wait broke off before its time, as it does without room, the answer so far would name a timeout. */
    private fun endWaited(): T? {
        val isCutShort = hasThreads && !wait.over.isCompleted && until.hasNotPassedNow()
        val answer = end()
        return if (isCutShort) null else answer
    }
}

/**
 * Blocks this thread until [job] has ended, or until [limit]. It parks rather than call runBlocking,
 * which inside another runBlocking runs that one's coroutines, and with them code of the app's that may never return.
 * It stops waiting where this thread cannot wait for want of memory.
 */
internal fun parkUntilEnded(limit: TimeMark, job: Job) {
    try {
        val thread = currentParkableThread()
        val wake = job.invokeOnCompletion { thread.unpark() }
        parkUntil(thread, limit) { job.isCompleted }
        wake.dispose()
    } catch (_: Throwable) {
        // The caller reports what is still queued, which beats what broke here reaching the app.
    }
}

/** Waits in a task of the logger's, whose thread this may block, until [job] has ended, or until [limit]. */
internal suspend fun waitInTask(job: Job, limit: TimeMark) {
    if (hasThreads) parkUntilEnded(limit, job) else withinLimit(-limit.elapsedNow()) { job.join() }
}
