package com.fromwau.kern.logger

import kotlin.time.ComparableTimeMark
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** How a flush of one sink ended. */
internal sealed interface FlushEnd {
    /** All that was queued before it is written or lost. */
    data object Settled : FlushEnd

    data class StillQueued(val pending: Pending) : FlushEnd
}

/**
 * Something that waits for a sink to get to a state. Its functions and [answer] are guarded by the sink's lock.
 *
 * @param look the answer once the state gives one, given what was just said of the sink; null until then.
 * @param soFar the answer where the time is over first.
 */
internal class SinkWait<T : Any>(
    val look: (said: Action?) -> T?,
    val soFar: () -> T,
) {
    /** Null until there is one, and never changed after. */
    var answer: T? = null
        private set

    /** Completed after the sink's lock is given back, once there is an [answer]. */
    val over: CompletableJob = Job()

    /** Whether there is an [answer] now that [said] was said. */
    fun isAnsweredBy(said: Action?): Boolean {
        if (answer == null) answer = look(said)
        return answer != null
    }

    fun end(): T = answer ?: soFar().also { answer = it }
}

/**
 * A flush or close asked of a sink, which goes on whether or not anyone waits for it. To be ended by [await] or
 * [block], as the sink keeps it until then or until it has an answer.
 *
 * @param until when the wait ends at the latest.
 * @param answering makes what a caller that waits is resumed on, never the sink's worker.
 * @param runHere does the sink's steps on this thread where none can wait.
 * @param end the answer there is, or the one so far.
 */
internal class Asked<T : Any>(
    private val wait: SinkWait<T>,
    private val until: ComparableTimeMark,
    private val answering: () -> CoroutineDispatcher,
    private val runHere: () -> T,
    private val end: () -> T,
) {
    suspend fun await(): T {
        try {
            if (!wait.over.isCompleted) {
                withContext(answering()) { withTimeoutOrNull(-until.elapsedNow()) { wait.over.join() } }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // As on a full heap: the answer so far beats what broke here.
        } finally {
            // For a cancelled caller too, or the sink would keep the wait.
            val _ = end()
        }
        return end()
    }

    fun block(): T {
        if (hasThreads) {
            if (!wait.over.isCompleted) parkUntilEnded(listOf(wait.over), until)
            return end()
        }
        return try {
            runHere()
        } catch (_: Throwable) {
            // As in await.
            end()
        }
    }
}
