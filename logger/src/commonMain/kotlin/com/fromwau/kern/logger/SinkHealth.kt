package com.fromwau.kern.logger

import kotlin.time.Instant

/**
 * What one sink has failed to take, read from [InstalledSink.health]. Counts are since the sink was configured. It
 * changes only when something is dropped, fails or recovers, so collecting it costs nothing while all is well.
 *
 * @param dropped entries the sink never got: lost to a full queue, to a [SinkFailure.Drop] failure or its backoff, to a
 *   call that returned [SinkError.Rejected] for them, to a [ConfiguredSink.transform] that threw, to a full stack or
 *   memory, to a close or a removal that gave up on them, lines a `FileSink` could not put back after its file was
 *   deleted, or console lines Node.js took but could not write.
 * @param failures writes that failed, retries included, and closes that failed.
 * @param failingSince the first failure of the current streak, or null once a write succeeds again. Also set while the
 *   logger cannot start what writes to the sink, as where no thread can be had.
 * @param lastError the most recent failure, kept after the sink recovers; null if it never failed. While the logger
 *   cannot start what writes to the sink it says why, as [SinkError.Dropped] with a [Thrown], and the entries wait.
 */
public data class SinkHealth(
    val dropped: Long = 0,
    val failures: Long = 0,
    val failingSince: Instant? = null,
    val lastError: SinkError? = null,
)
