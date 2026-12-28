package com.fromwau.kern.logger

import kotlin.time.Duration
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job

/**
 * How a close of [sink] ended.
 *
 * @param failure what went wrong, if anything.
 * @param closeDrops how many entries closes dropped that this one reports as lost; null for all of them.
 * @param abandon which giving up of the sink's queue this close did, counted from one; zero for none.
 */
internal class CloseEnd(
    val sink: InstalledSink,
    val failure: SinkError?,
    val closeDrops: Long? = null,
    val abandon: Long = 0,
)

/**
 * How long a flush or close waits for each sink: for its timeout in all, and no longer than [idle] without the sink
 * taking anything.
 */
internal class WaitLimit(timeout: Duration, val idle: Duration) {
    /** False where there is no time to wait at all. */
    val hasTime: Boolean = timeout.isPositive() && idle.isPositive()

    val deadline: TimeMark = TimeSource.Monotonic.markNow() + if (hasTime) timeout else Duration.ZERO

    /** How long is left for a sink that took something at [lastTaken]. */
    fun leftSince(lastTaken: TimeMark): Duration = minOf(-deadline.elapsedNow(), idle - lastTaken.elapsedNow())
}

/**
 * One close of [sinks], covering what is queued as it is made on the thread that calls it. Each sink drains and closes
 * by itself on threads of the logger's own, so the caller only waits, and never past the timeout of [limit] and
 * a short grace.
 *
 * @param callingHere the sinks the close came from the inside of, which it must neither wait for nor call.
 * @param once whether a sink is not closed again when nothing was written since its last close.
 * @param isBlocking whether [block] follows, or else [await].
 */
internal class Closing(
    private val sinks: List<InstalledSink>,
    private val callingHere: List<InstalledSink>,
    private val limit: WaitLimit,
    private val once: (InstalledSink) -> Boolean,
    isBlocking: Boolean,
) {
    private val waits = sinks.filter { it !in callingHere }.associateWith { sink ->
        if (limit.hasTime || isBlocking && sink.isSentByBlockingClose) sink.beginWait() else sink.dropQueued()
    }

    /** What [close] returns, or null where it throws, as on a full heap: that sink stays open, and the others close. */
    private inline fun <T> orNull(close: () -> T): T? = try {
        close()
    } catch (_: Throwable) {
        null
    }

    /** Blocks until the sinks are closed; where a thread cannot wait, closes them on this one. */
    fun block(): List<CloseEnd> {
        if (!hasThreads) {
            return sinks.map { sink ->
                val wait = waits[sink]
                if (wait == null) {
                    leftOpen(sink)
                } else {
                    orNull { sink.closeHere(wait, limit, once(sink), callingHere) } ?: sink.cutOff(wait)
                }
            }
        }
        val closes = start()
        parkUntilEnded(closes.filterNotNull(), outerLimit(limit.deadline))
        return ends(closes)
    }

    /** [block] without blocking a thread, with [waiter] to end the wait in time. */
    suspend fun await(waiter: Waiter): List<CloseEnd> {
        // Before any suspension, so a caller cancelled at once has still asked for the close.
        val closes = start()
        waiter.awaitEnded(closes.filterNotNull(), outerLimit(limit.deadline))
        return ends(closes)
    }

    private fun start(): List<Deferred<CloseEnd>?> = sinks.map { sink ->
        waits[sink]?.let { orNull { sink.startClosing(it, limit, once(sink), callingHere) } }
    }

    private fun ends(closes: List<Deferred<CloseEnd>?>): List<CloseEnd> =
        sinks.mapIndexed { i, sink -> closes[i]?.resultOrNull() ?: waits[sink]?.let(sink::cutOff) ?: leftOpen(sink) }

    /** The end of a close from inside a call into [sink], which goes on after it. */
    private fun leftOpen(sink: InstalledSink) = CloseEnd(sink, SinkError.TimedOut(sink.queued))
}

/**
 * How long a flush or close waits at most. What it started runs no code but the logger's and ends by itself within
 * about one [CLOSE_GRACE]; the second is for a process that gives it a thread late, or never.
 */
internal fun outerLimit(deadline: TimeMark): TimeMark = deadline + CLOSE_GRACE * 2

internal fun TimeMark.isBefore(other: TimeMark): Boolean = elapsedNow() > other.elapsedNow()

/**
 * Blocks this thread until every one of [jobs] has ended, or until [limit]. It parks rather than call runBlocking,
 * which inside another runBlocking runs that one's coroutines, and with them code of the app's that may never return.
 * It stops waiting where this thread cannot wait for want of memory.
 */
internal fun parkUntilEnded(jobs: List<Job>, limit: TimeMark) {
    try {
        val thread = currentParkableThread()
        val wakes = jobs.map { job -> job.invokeOnCompletion { thread.unpark() } }
        parkUntil(thread, limit) { jobs.all { it.isCompleted } }
        wakes.forEach { it.dispose() }
    } catch (_: Throwable) {
        // The caller reports what is still queued, which beats what broke here reaching the app.
    }
}

/** What this ended with, or null while it has not. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T> Deferred<T>.resultOrNull(): T? =
    if (isCompleted && getCompletionExceptionOrNull() == null) getCompleted() else null
