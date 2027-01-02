package com.fromwau.kern.logger

import kotlin.time.Instant

/**
 * What one sink has failed to take, read from [InstalledSink.health]. Counts are since the sink was configured. It
 * changes only when something is dropped, fails or recovers, so collecting it costs nothing while all is well.
 *
 * @param droppedBy how many entries the sink never got, by what lost them. A cause that lost none is not in it. Null
 *   once the count may be wrong, as a full memory can end the logger in the middle of counting, or in the middle of
 *   a write, whose entries then count as lost though the sink may have taken them. It stays null for as long as the
 *   sink is configured, and [hadNoRoom] is true then too.
 * @param failures writes that failed, retries included, and closes that failed.
 * @param failingSince the first failure of the current streak, or null once a write succeeds again. Also set while the
 *   logger cannot start what writes to the sink, as where no thread can be had.
 * @param lastError the most recent failure, kept after the sink recovers; null if it never failed. While the logger
 *   cannot start what writes to the sink it says why, as [SinkError.Dropped] with a [Thrown], and the entries wait.
 * @param hadNoRoom whether the sink may have lost entries that [droppedBy] does not count, as the stack or the memory
 *   was full: a log call that finds it so drops its entry, and has no room to count it. True also where the sink lost
 *   none, as the logger knows only that a log call at a level the sink takes broke off.
 */
public data class SinkHealth(
    val droppedBy: Map<DropCause, Long>? = emptyMap(),
    val failures: Long = 0,
    val failingSince: Instant? = null,
    val lastError: SinkError? = null,
    val hadNoRoom: Boolean = false,
) {
    /** How many entries the sink never got, for any [DropCause]; null where [droppedBy] is. */
    val dropped: Long?
        get() = droppedBy?.values?.sum()
}

/** What made a sink lose entries, as [SinkHealth.droppedBy] counts them. */
public enum class DropCause {
    /** Its queue was full, and [LogSink.drop] chose them. */
    QUEUE_FULL,

    /**
     * Their write failed under [SinkFailure.Drop], or its backoff was running. Also console lines that Node.js took and
     * then could not write. A call that was cut off, such as a send of a [SuspendingSink] that took longer than its
     * timeout, counts as failed too: its server may have taken the entries all the same, which nobody can know.
     */
    FAILED,

    /** The sink returned [SinkError.Rejected] for them. */
    REJECTED,

    /** A close or the sink's removal gave up on them, or they were logged to a sink that was closed for good. */
    CLOSED,

    /**
     * Anything else: a [ConfiguredSink.transform] that threw, or lines a `FileSink` could not put back after its file
     * was deleted.
     */
    OTHER,
}
