package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok

/** A [value] reported under a sink's [name], which several sinks may share. */
internal data class Named<out T>(val name: String, val value: T)

/** [count] entries that a removed sink called [name] lost, kept for the next flush unless a close reports them. */
internal class KeptLoss(val name: String, val count: Long)

/** Each name's counts summed into one, in the order each name first comes. */
internal fun sumByName(counts: List<Named<Long>>): Map<String, Long> =
    counts.groupBy({ it.name }, { it.value }).mapValues { (val all = value) -> all.sum() }

/**
 * Each name's [Pending]s summed into one, in the order each name first comes: [Pending.TimedOut] when all timed out,
 * otherwise [Pending.GaveUp] with the error of the first that gave up.
 */
internal fun pendingByName(pending: List<Named<Pending>>): Map<String, Pending> =
    pending.groupBy({ it.name }, { it.value }).mapValues { (val all = value) ->
        val count = all.sumOf { it.count }
        all.firstNotNullOfOrNull { it as? Pending.GaveUp }?.copy(count = count) ?: Pending.TimedOut(count)
    }

/** `Ok` when no name in [errors] has any, or [CloseError] with each name's errors folded into one list. */
internal fun closeResult(errors: List<Named<List<SinkError>>>): EmptyResult<CloseError> {
    val failed = errors
        .groupBy({ it.name }, { it.value })
        .mapValues { (val lists = value) -> foldCloseErrors(lists.flatten()) }
        .filterValues { it.isNotEmpty() }
    return if (failed.isEmpty()) Ok(Unit) else Err(CloseError(failed))
}

/** One [SinkError.TimedOut] and one [SinkError.Lost], each summed, every other error once, Lost last. */
internal fun foldCloseErrors(errors: List<SinkError>): List<SinkError> {
    val timedOut = SinkError.TimedOut(errors.filterIsInstance<SinkError.TimedOut>().sumOf { it.pending })
    val lost = errors.filterIsInstance<SinkError.Lost>().sumOf { it.count }
    val failures = errors
        .filterNot { it is SinkError.Lost }
        .map { if (it is SinkError.TimedOut) timedOut else it }
        .distinct()
    return failures + listOfNotNull(SinkError.Lost(lost).takeIf { lost > 0 })
}
