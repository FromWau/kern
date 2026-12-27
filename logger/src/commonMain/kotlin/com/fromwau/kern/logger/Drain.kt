package com.fromwau.kern.logger

import kotlin.time.TimeMark
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred

/** One flush of [sinks], covering what is queued as it is made on the thread that calls it. */
internal class Drain(
    val sinks: List<InstalledSink>,
    /** The sinks this call came from the inside of, which it must neither wait for nor call. */
    private val callingHere: List<InstalledSink>,
) {
    private val waits = sinks.filter { it !in callingHere }.map { it.beginWait() }

    /**
     * Waits for every sink's worker until [deadline], on threads of [scope], with [waiter] to end the wait in time.
     * Returns why each sink whose queue did not drain did not.
     */
    suspend fun await(scope: CoroutineScope, waiter: Waiter, deadline: TimeMark): Map<InstalledSink, Pending> {
        val drains = start(scope, deadline)
        waiter.awaitEnded(drains.values.filterNotNull(), outerLimit(deadline))
        return undrained(drains)
    }

    /** [await] blocking this thread. */
    fun block(scope: CoroutineScope, deadline: TimeMark): Map<InstalledSink, Pending> {
        val drains = start(scope, deadline)
        if (drains.isNotEmpty()) parkUntilEnded(drains.values.filterNotNull(), outerLimit(deadline))
        return undrained(drains)
    }

    /** What waits for each sink not drained yet; null where that cannot start, which leaves the queue to its worker. */
    private fun start(scope: CoroutineScope, deadline: TimeMark): Map<InstalledSink.Wait, Deferred<Drained>?> =
        waits.filterNot { it.isOver }.associateWith { wait ->
            try {
                scope.asyncWithRoom {
                    val pending = wait.sink.awaitDrained(wait, deadline, retryFailureEndsWait = true)
                    if (pending == null) Drained.Yes else Drained.No(pending)
                }
            } catch (_: Throwable) {
                null
            }
        }

    private fun undrained(drains: Map<InstalledSink.Wait, Deferred<Drained>?>): Map<InstalledSink, Pending> =
        undrained { wait ->
            when (val drained = drains[wait]?.resultOrNull()) {
                Drained.Yes -> null
                is Drained.No -> drained.pending
                // Over before it was waited for, or not by the limit, but maybe written since.
                null -> if (wait.isOver) null else Pending.TimedOut(wait.sink.queued)
            }
        }

    /** How many entries of [sink] a close dropped while this waited for it. */
    fun droppedByCloseOf(sink: InstalledSink): Long =
        waits.firstOrNull { it.sink === sink }?.let(sink::droppedByCloseSince) ?: 0

    /** [block] where a thread cannot wait: writes each queue on this one. */
    fun writeHere(deadline: TimeMark): Map<InstalledSink, Pending> =
        undrained { it.sink.writeHere(it, deadline) }

    private inline fun undrained(drain: (InstalledSink.Wait) -> Pending?): Map<InstalledSink, Pending> = buildMap {
        sinks.filter { it in callingHere }.forEach { put(it, Pending.TimedOut(it.queued)) }
        waits.forEach { wait -> drain(wait)?.let { put(wait.sink, it) } }
    }
}

/** Whether a sink's queue drained during a flush. */
private sealed interface Drained {
    data object Yes : Drained

    data class No(val pending: Pending) : Drained
}
