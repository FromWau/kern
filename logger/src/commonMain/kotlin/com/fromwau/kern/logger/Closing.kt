package com.fromwau.kern.logger

import kotlin.time.Duration
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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
 * One close of [sinks], covering what is queued as it is made on the thread that calls it. Each sink drains and closes
 * by itself on threads of the logger's own, so the caller only waits, and never past [timeout] and a short grace.
 *
 * @param callingHere the sinks the close came from the inside of, which it must neither wait for nor call.
 * @param once whether a sink is not closed again when nothing was written since its last close.
 */
internal class Closing(
    private val sinks: List<InstalledSink>,
    private val callingHere: List<InstalledSink>,
    timeout: Duration,
    private val once: (InstalledSink) -> Boolean,
) {
    private val deadline: TimeMark = TimeSource.Monotonic.markNow() + timeout.coerceAtLeast(Duration.ZERO)
    private val waits = sinks.filter { it !in callingHere }.associateWith { it.beginWait() }

    /** Blocks until the sinks are closed; where a thread cannot wait, closes them on this one. */
    fun block(): List<CloseEnd> {
        if (!hasThreads) {
            return sinks.map { sink ->
                waits[sink]?.let { sink.closeHere(it, deadline, once(sink), callingHere) } ?: leftOpen(sink)
            }
        }
        val closes = start()
        parkUntilEnded(closes, outerLimit(deadline))
        return ends(closes)
    }

    suspend fun await(): List<CloseEnd> {
        // Before any suspension, so a caller cancelled at once has still asked for the close.
        val closes = start()
        // Off the caller's dispatcher, so the timeout runs in real time even under a test's virtual clock.
        withContext(sinkDispatcher()) {
            if (hasThreads) {
                val _ = withTimeoutOrNull(-outerLimit(deadline).elapsedNow()) { closes.joinAll() }
            } else {
                // No sink can hang while this thread waits, only have used up the time of the others.
                closes.joinAll()
            }
        }
        return ends(closes)
    }

    private fun start(): List<Deferred<CloseEnd>> = sinks.map { sink ->
        waits[sink]?.let { sink.startClosing(it, deadline, once(sink), callingHere) }
            ?: CompletableDeferred(leftOpen(sink))
    }

    private fun ends(closes: List<Deferred<CloseEnd>>): List<CloseEnd> =
        sinks.mapIndexed { i, sink -> closes[i].resultOrNull() ?: waits[sink]?.let(sink::cutOff) ?: leftOpen(sink) }

    /** The end of a close from inside a call into [sink], which goes on after it. */
    private fun leftOpen(sink: InstalledSink) = CloseEnd(sink, SinkError.TimedOut(sink.queued))
}

/**
 * How long a flush or close waits at most. What it started runs no code but the logger's and ends by itself within
 * about one [CLOSE_GRACE]; the second is for a process that gives it a thread late, or never.
 */
internal fun outerLimit(deadline: TimeMark): TimeMark = deadline + CLOSE_GRACE * 2

/**
 * Blocks this thread until every one of [jobs] has ended, or until [limit]. It parks rather than call runBlocking,
 * which inside another runBlocking runs that one's coroutines, and with them code of the app's that may never return.
 */
internal fun parkUntilEnded(jobs: List<Job>, limit: TimeMark) {
    val thread = currentParkableThread()
    val wakes = jobs.map { job -> job.invokeOnCompletion { thread.unpark() } }
    parkUntil(thread, limit) { jobs.all { it.isCompleted } }
    wakes.forEach { it.dispose() }
}

/** What this ended with, or null while it has not. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T> Deferred<T>.resultOrNull(): T? =
    if (isCompleted && getCompletionExceptionOrNull() == null) getCompleted() else null
