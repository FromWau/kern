package com.fromwau.kern.logger

import com.fromwau.kern.result.ResultError

/**
 * Why a sink did not take an entry, or did not close in time. A sink of your own reports its failures as [Dropped], or
 * as [Rejected] where trying again cannot help, each carrying its own typed reason.
 */
public sealed interface SinkError : ResultError {
    /**
     * The sink could not take the entry, for the reason in [error]: the sink's own typed error, such as kern:fs's
     * `FileError` from a `FileSink` or kern:terminal's `WriteError` from a console sink, or [Thrown] when its write or
     * close threw.
     */
    public data class Dropped(val error: ResultError) : SinkError

    /**
     * The sink will never accept the entries of this call, for the reason in [error], so do not try them again: a
     * server that answers 400 or 413, for example. For one that may accept them later, such as after a timeout, a 429
     * or a 503, return [Dropped].
     *
     * The entries are lost and counted in [SinkHealth.dropped], under [SinkFailure.Retry] too, and the next ones go out
     * at once, without a backoff.
     *
     * @param entries which entries of the call it holds for, the very ones the call was given: they are lost, and the
     *   others count as written, so a sink that sends a refused batch again one by one loses only the bad ones. An
     *   entry that was not in the call does not count. The list is read once, right after the call; where that throws,
     *   all entries of the call are lost. Null for the whole call: of a [SuspendingSink] every entry it was given is
     *   lost then. When such a call also had the logger's warning about dropped entries in it, the entries come once
     *   more without that before they are lost.
     */
    public data class Rejected(val error: ResultError, val entries: List<LogEntry>? = null) : SinkError {
        /** Says how many [entries] there are and not what is in them, as it is written to standard error. */
        override fun toString(): String =
            if (entries == null) "Rejected(error=$error)" else "Rejected(error=$error, entries=${entries.size})"
    }

    /**
     * The sink was closed and cannot take the entry. No built-in sink returns it, since each reopens what it needs on
     * the next entry; it is there for a sink of your own that cannot. [InstalledSink.close] also returns it for a
     * handle that is [SinkState.Done].
     */
    public data object ClosedAlready : SinkError

    /**
     * A close ran out of time with [pending] entries not yet written, a write still running then included. It drops
     * them, each counted once in [SinkHealth.dropped], all but a write still running, which may yet land. The sink is
     * closed once that write returns. In a process that gave the logger no thread in time to drop them, they stay
     * queued and may yet land too. Every later close counts the dropped entries in [Lost]. With none pending,
     * nothing is left in the queue but the sink's own close did not return in time, or could not start because an
     * earlier call into the same sink still hangs. It then prints as a sentence saying so.
     *
     * On Node.js, [Logger.awaitClosed] also counts console lines that Node has taken but not written yet. Like a write
     * still running they are not dropped, and may yet land.
     *
     * Called from inside the sink's own write, a close cannot wait for that sink. It reports what is queued, drops
     * nothing and leaves the sink open. So does a close on a nearly full stack, for every sink, an idle one included.
     */
    public data class TimedOut(val pending: Int) : SinkError {
        override fun toString(): String =
            if (pending > 0) {
                "TimedOut(pending=$pending)"
            } else {
                "TimedOut(pending=0: nothing is left in the queue, but the sink is not closed yet)"
            }
    }

    /**
     * A close found that [count] entries were lost under the sink's name since it was first added, a sink removed and
     * added back included, for any reason [SinkHealth.dropped] counts. Every close reports the whole count, a loss a
     * flush already reported included, so the last close alone tells whether anything was lost. Entries a timed-out
     * close drops are counted in its [TimedOut], and in [Lost] from the next close on.
     */
    public data class Lost(val count: Long) : SinkError
}

/**
 * What a sink's write or close threw, any [Throwable], an [Error] included, passed through as it is. The logger also
 * writes it with its stack trace to standard error and to its other sinks.
 */
public data class Thrown(val throwable: Throwable) : ResultError

/** Why [Logger.configure] refused a new config. Nothing changed. */
public sealed interface ConfigError : ResultError {
    /** Two sinks in the new list are called [name]. */
    public data class NameTaken(val name: String) : ConfigError

    /**
     * The sink [name] asked for something impossible, such as a capacity below one, a negative backoff, an endless wait
     * or timeout, a level for a tag with an empty part or a `FileSink` that keeps no rolled file. Or it wraps a
     * [SuspendingSink] with `by`, which would lose every entry.
     */
    public data class Invalid(
        val name: String,
        val reason: String,
    ) : ConfigError
}

/** Why [Logger.flush] or [Logger.awaitFlushed] returned an error: entries were lost. */
public sealed interface FlushError : ResultError {
    /**
     * Entries were lost since the last flush or close.
     *
     * @param lost how many entries were lost under each name since the last flush or close, for any reason
     *   [SinkHealth.dropped] counts. Only the names that lost something are listed; a sink removed by
     *   [Logger.configure] adds into the entry of its name. A flush reports each loss once, so the next flush returns
     *   `Ok` unless more were lost.
     * @param stillQueued the sinks that still hold entries queued before the flush, by name, as [Flushed.StillQueued]
     *   lists them; empty when every sink wrote everything.
     */
    public data class Lost(
        val lost: Map<String, Long>,
        val stillQueued: Map<String, Pending>,
    ) : FlushError
}

/**
 * What went wrong for each sink that did not close cleanly, by name: [SinkError.TimedOut] or the error its own close
 * returned first, then [SinkError.Lost] when entries were lost under that name.
 *
 * ```kotlin
 * Log.close().onError { failed -> failed.errors["file:app.log"]?.let { System.err.println("app.log: $it") } }
 * ```
 *
 * Each name is one entry: a sink removed while still draining, or one that lost entries before it was removed, adds
 * into the entry of its name, with one [SinkError.TimedOut] and one [SinkError.Lost], each summed. Every name not
 * listed wrote everything, never lost anything and closed cleanly.
 */
public data class CloseError(val errors: Map<String, List<SinkError>>) : ResultError
