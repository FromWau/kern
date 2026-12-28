package com.fromwau.kern.logger

import kotlin.time.Instant

/**
 * What one sink has failed to take, read from [InstalledSink.health]. Counts are since the sink was configured. It
 * changes only when something is dropped, fails or recovers, so collecting it costs nothing while all is well.
 *
 * @param droppedBy how many entries the sink never got, by what lost them. A cause that lost none is not in it.
 * @param failures writes that failed, retries included, and closes that failed.
 * @param failingSince the first failure of the current streak, or null once a write succeeds again. Also set while the
 *   logger cannot start what writes to the sink, as where no thread can be had.
 * @param lastError the most recent failure, kept after the sink recovers; null if it never failed. While the logger
 *   cannot start what writes to the sink it says why, as [SinkError.Dropped] with a [Thrown], and the entries wait.
 */
public data class SinkHealth(
    val droppedBy: Map<DropCause, Long> = emptyMap(),
    val failures: Long = 0,
    val failingSince: Instant? = null,
    val lastError: SinkError? = null,
) {
    /** How many entries the sink never got, for any [DropCause]. */
    val dropped: Long
        get() = droppedBy.values.sum()

    internal fun losing(count: Long, cause: DropCause): SinkHealth =
        if (count == 0L) this else copy(droppedBy = droppedBy + (cause to (droppedBy[cause] ?: 0) + count))
}

/** What made a sink lose entries, as [SinkHealth.droppedBy] counts them. */
public enum class DropCause {
    /** Its queue was full, and [LogSink.drop] chose them. */
    QUEUE_FULL,

    /**
     * Their write failed under [SinkFailure.Drop], or its backoff was running. Also console lines that Node.js took and
     * then could not write.
     */
    FAILED,

    /** The sink returned [SinkError.Rejected] for them. */
    REJECTED,

    /** A close or the sink's removal gave up on them, or they were logged to a sink that was closed for good. */
    CLOSED,

    /** Their log calls found the stack or the memory full, and so had no room to queue them. */
    NO_ROOM,

    /**
     * Anything else: a [ConfiguredSink.transform] that threw, a log call that found the stack or the memory full, a
     * worker that failed between two calls into the sink, or lines a `FileSink` could not put back after its file was
     * deleted.
     */
    OTHER,
}
