package com.fromwau.kern.logger

import kotlin.time.Duration
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One close of [sinks], covering what is queued as it is made on the thread that calls it. Each sink drains and closes
 * by itself on threads of the logger's own, so the caller only waits, and never past [timeout] and a short grace.
 *
 * @param callingHere the sinks the close came from the inside of, which it must neither wait for nor call.
 * @param alsoReported what the close reports besides.
 * @param once whether a sink is not closed again when nothing was written since its last close.
 */
internal class Closing(
    private val sinks: List<InstalledSink>,
    private val callingHere: List<InstalledSink>,
    timeout: Duration,
    private val alsoReported: List<Named<List<SinkError>>> = emptyList(),
    private val once: (InstalledSink) -> Boolean,
) {
    private val deadline: TimeMark = TimeSource.Monotonic.markNow() + timeout
    private val waits = sinks.filter { it !in callingHere }.associateWith { it.beginWait() }
    private val started: List<Deferred<List<SinkError>>> by lazy(LazyThreadSafetyMode.NONE) {
        sinks.map { sink ->
            waits[sink]?.let { sink.startClosing(it, deadline, once(sink), callingHere) } ?: CompletableDeferred(leftOpen(sink))
        }
    }

    /** Blocks until the sinks are closed; where a thread cannot wait, closes them on this one. */
    fun block(): List<Named<List<SinkError>>> = runBlockingOrNull { awaitStarted() }
        ?: named { sink -> waits[sink]?.let { sink.closeHere(it, deadline, once(sink), callingHere) } ?: leftOpen(sink) }

    suspend fun await(): List<Named<List<SinkError>>> {
        // Before any suspension, so a caller cancelled at once has still asked for the close.
        val _ = started
        // Off the caller's dispatcher, so the timeout runs in real time even under a test's virtual clock.
        return withContext(sinkDispatcher()) { awaitStarted() }
    }

    private suspend fun awaitStarted(): List<Named<List<SinkError>>> {
        // Each ends by itself within one grace. The second is for one held up by a lock that this thread holds, as in
        // code resumed in place inside a change of the sink's state.
        val _ = withTimeoutOrNull(CLOSE_GRACE * 2 - deadline.elapsedNow()) { started.forEach { it.join() } }
        val closed = started.map { if (it.isCompleted) it.await() else null }
        return named { sink -> closed[sinks.indexOf(sink)] ?: listOf(SinkError.TimedOut(sink.queued)) }
    }

    private fun leftOpen(sink: InstalledSink) = sink.closeErrors(SinkError.TimedOut(sink.queued))

    private inline fun named(errorsOf: (InstalledSink) -> List<SinkError>): List<Named<List<SinkError>>> =
        sinks.map { Named(it.name, errorsOf(it)) } + alsoReported
}
