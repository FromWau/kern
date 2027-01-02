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
     * handle whose sink [Logger.configure] removed.
     */
    public data object ClosedAlready : SinkError

    /**
     * A close ran out of time with [pending] entries not yet written, a write still running then included. It drops
     * them, all but a write still running, which may yet land. The sink is closed once that write returns. In a process
     * that gave the logger no thread in time to drop them, they stay queued and may yet land too. With none pending,
     * nothing is left in the queue but the sink's own close did not return in time. It then prints as a sentence
     * saying so.
     *
     * On Node.js, [Logger.awaitClosed] also counts console lines that Node has taken but not written yet. Like a write
     * still running they are not dropped, and may yet land.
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
     * The sink lost [count] entries since it was added, for any reason [SinkHealth.dropped] counts, those that the
     * close reporting this dropped included. Every flush and close reports the whole count, so the last one alone
     * tells whether anything was lost.
     *
     * @param count null where nobody can say how many, as [SinkHealth.droppedBy] tells. Zero where [hadNoRoom] is all
     *   there is to say.
     * @param lastError what the sink failed with last, as [SinkHealth.lastError]; null if it never did.
     * @param hadNoRoom whether the sink may have lost more than [count], as [SinkHealth.hadNoRoom].
     */
    public data class Lost(
        val count: Long?,
        val lastError: SinkError? = null,
        val hadNoRoom: Boolean = false,
    ) : SinkError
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
     * The new sink [name] was removed from this logger before and is still in use: it is writing what it had queued, or
     * a call into it, the close after a late one included, has not returned. One sink object gets one call at a time,
     * so add it again once its old handle is [SinkState.Done.Closed], or add another object, which may have the same
     * name.
     *
     * On Node.js the sink is also in use while Node still holds console lines of it for a pipe, though its old handle
     * may be [SinkState.Done.Closed] by then.
     */
    public data class StillInUse(val name: String) : ConfigError

    /**
     * The sink [name] asked for something impossible, such as a capacity below one, a negative backoff, an endless wait
     * or timeout, a level for a tag with an empty part or a `FileSink` that keeps no rolled file. Or it wraps a
     * [SuspendingSink] with `by`, which would lose every entry.
     */
    public data class Invalid(
        val name: String,
        val reason: String,
    ) : ConfigError

    /**
     * The stack or the memory was full before the change. Or the block of [Logger.configure], or a property of a new
     * sink, threw what looks the same: a `VirtualMachineError` on the JVM and Android, an `OutOfMemoryError` on
     * native, or on JS a `RangeError`, which `ByteArray(-1)` throws too, or Firefox's `InternalError`.
     */
    public data object NoRoom : ConfigError
}

/** Why [Logger.flush] or [Logger.awaitFlushed] returned an error. */
public sealed interface FlushError : ResultError {
    /**
     * Entries were lost, now or before.
     *
     * @param lost what was lost under each name since its sink was added, for any reason [SinkHealth.dropped] counts,
     *   with the sink's last error. Only the names that lost something are listed, and every flush lists them again. A
     *   sink removed by [Logger.configure] adds into the entry of its name until it is done.
     * @param stillQueued the sinks that still hold entries queued before the flush, by name, as [Flushed.StillQueued]
     *   lists them; empty when every sink wrote everything.
     */
    public data class Lost(
        val lost: Map<String, SinkError.Lost>,
        val stillQueued: Map<String, Pending>,
    ) : FlushError

    /**
     * It was asked for from inside a call into the sink [sink], or by a collector resumed in place by that sink's
     * worker, where it would wait for itself. Nothing was flushed.
     */
    public data class CalledFromSink(val sink: String) : FlushError

    /** The stack or the memory was full. What is queued stays queued, and a hold may have gone on. */
    public data object NoRoom : FlushError
}

/** Why [Logger.close], [Logger.awaitClosed] or [InstalledSink.close] returned an error. */
public sealed interface CloseError : ResultError {
    /**
     * What went wrong for each sink that did not close cleanly, by name: [SinkError.TimedOut] or the error its own
     * close returned first, then [SinkError.Lost] when it lost entries.
     *
     * ```kotlin
     * Log.close().onError { error ->
     *     if (error is CloseError.Failed) error.errors["file:app.log"]?.let { System.err.println("app.log: $it") }
     * }
     * ```
     *
     * Each name is one entry: a sink removed while still draining adds into the entry of its name, with one
     * [SinkError.TimedOut] and one [SinkError.Lost], each summed. Every configured sink whose name is not listed wrote
     * everything, never lost anything and closed cleanly.
     */
    public data class Failed(val errors: Map<String, List<SinkError>>) : CloseError

    /**
     * It was asked for from inside a call into the sink [sink], or by a collector resumed in place by that sink's
     * worker, where it would wait for itself. Nothing was closed.
     */
    public data class CalledFromSink(val sink: String) : CloseError

    /** The stack or the memory was full. Some sinks may have been closed, and what is queued may stay queued. */
    public data object NoRoom : CloseError
}
