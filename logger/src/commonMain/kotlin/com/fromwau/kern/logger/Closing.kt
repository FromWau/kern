package com.fromwau.kern.logger

import kotlin.time.Duration
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.joinAll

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
 * @param scope what outlives a cancelled caller, for the thread that waits for it.
 * @param once whether a sink is not closed again when nothing was written since its last close.
 */
internal class Closing(
    private val sinks: List<InstalledSink>,
    private val callingHere: List<InstalledSink>,
    timeout: Duration,
    private val scope: CoroutineScope,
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
        scope.awaitEnded(closes, outerLimit(deadline))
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
 * It stops waiting once [givenUp] is completed, or where this thread cannot wait for want of memory.
 */
internal fun parkUntilEnded(jobs: List<Job>, limit: TimeMark, givenUp: Job? = null) {
    try {
        val thread = currentParkableThread()
        val wakes = (jobs + listOfNotNull(givenUp)).map { job -> job.invokeOnCompletion { thread.unpark() } }
        parkUntil(thread, limit) { givenUp?.isCompleted == true || jobs.all { it.isCompleted } }
        wakes.forEach { it.dispose() }
    } catch (_: Throwable) {
        // The caller reports what is still queued, which beats what broke here reaching the app.
    }
}

/**
 * [parkUntilEnded] for a coroutine, which a cancel ends at once: a thread of the logger's own parks for it. Not a
 * timeout of the coroutine library, whose one thread for them a full heap may have ended for good, and with it this
 * wait. Where no thread can wait nothing can hang either, so there it waits for [jobs] alone.
 */
internal suspend fun CoroutineScope.awaitEnded(jobs: List<Job>, limit: TimeMark) {
    if (jobs.all { it.isCompleted }) return currentCoroutineContext().ensureActive()
    if (!hasThreads) return jobs.joinAll()
    val givenUp = Job()
    try {
        async(sinkDispatcher()) { parkUntilEnded(jobs, limit, givenUp) }.join()
    } finally {
        val _ = givenUp.complete()
    }
}

/** What this ended with, or null while it has not. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T> Deferred<T>.resultOrNull(): T? =
    if (isCompleted && getCompletionExceptionOrNull() == null) getCompleted() else null
