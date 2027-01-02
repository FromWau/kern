package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.ResultError

/** A [value] reported under a sink's [name], which several sinks may share. */
internal data class Named<out T>(val name: String, val value: T)

/** Each name's losses summed into one, in the order the names first come, with the first last error there is. */
internal fun lostByName(losses: List<Named<SinkError.Lost>>): Map<String, SinkError.Lost> =
    losses.groupBy({ it.name }, { it.value }).mapValues { (val all = value) -> all.summed() }

/** With no count where one of them has none, as that is then not known of all together either. */
private fun List<SinkError.Lost>.summed(): SinkError.Lost {
    val counts = mapNotNull { it.count }
    return SinkError.Lost(
        count = if (counts.size == size) counts.sum() else null,
        lastError = firstNotNullOfOrNull { it.lastError },
        hadNoRoom = any { it.hadNoRoom },
    )
}

/**
 * Each name's [Pending]s summed into one, in the order each name first comes: [Pending.TimedOut] when all timed out,
 * otherwise [Pending.GaveUp] with the error of the first that gave up.
 */
internal fun pendingByName(pending: List<Named<Pending>>): Map<String, Pending> =
    pending.groupBy({ it.name }, { it.value }).mapValues { (val all = value) ->
        val count = all.sumOf { it.count }
        all.firstNotNullOfOrNull { it as? Pending.GaveUp }?.copy(count = count) ?: Pending.TimedOut(count)
    }

/** `Ok` when no name in [errors] has any, or [CloseError.Failed] with each name's errors folded into one list. */
internal fun closeResult(errors: List<Named<List<SinkError>>>): EmptyResult<CloseError> {
    val failed = errors
        .groupBy({ it.name }, { it.value })
        .mapValues { (val lists = value) -> foldCloseErrors(lists.flatten()) }
        .filterValues { it.isNotEmpty() }
    return if (failed.isEmpty()) Ok(Unit) else Err(CloseError.Failed(failed))
}

/**
 * One [SinkError.TimedOut] and one [SinkError.Lost], each summed, and every other error once, Lost last. Told apart by
 * the object they carry, so no equals or hashCode of the app's runs, which might not return.
 */
internal fun foldCloseErrors(errors: List<SinkError>): List<SinkError> {
    val timedOut = SinkError.TimedOut(errors.filterIsInstance<SinkError.TimedOut>().sumOf { it.pending })
    val lost = errors.filterIsInstance<SinkError.Lost>().summed()
    val failures = mutableListOf<SinkError>()
    for (error in errors) {
        if (error is SinkError.Lost) continue
        val folded = if (error is SinkError.TimedOut) timedOut else error
        val isNew = failures.none { it::class == folded::class && it.carried === folded.carried }
        if (isNew) failures += folded
    }
    return failures + listOfNotNull(lost.takeIf { it.count != 0L || it.hadNoRoom })
}

/** What tells this error apart: a sink may wrap the same one anew each time. */
private val SinkError.carried: Any
    get() = when (this) {
        is SinkError.Dropped -> error.thrownOrSelf
        is SinkError.Rejected -> error.thrownOrSelf
        SinkError.ClosedAlready, is SinkError.Lost, is SinkError.TimedOut -> this
    }

private val ResultError.thrownOrSelf: Any
    get() = (this as? Thrown)?.throwable ?: this
