package com.fromwau.kern.logger

import com.fromwau.kern.result.ResultError

/**
 * What a [Logger] has to say about its own trouble, for [LoggerConfig.onReport]. Printing [text] writes what the logger
 * would have written to standard error.
 *
 * ```kotlin
 * val onReport = { report: LoggerReport ->
 *     when (report) {
 *         is LoggerReport.SinkFailed -> System.err.println("mytool: cannot write ${report.sink}")
 *         else -> System.err.println(report.text)
 *     }
 * }
 * ```
 */
public sealed interface LoggerReport {
    /**
     * The lines the logger writes to standard error where [LoggerConfig.onReport] is not set, escaped and indented as
     * there, and with the stack trace of what was thrown.
     */
    public val text: String

    /**
     * A write or close of the sink called [sink] failed with [error]: [SinkError.Dropped] with [Thrown] where it threw,
     * and [SinkError.Rejected] where the sink will never accept those entries.
     */
    public data class SinkFailed(
        val sink: String,
        val error: SinkError,
        override val text: String,
    ) : LoggerReport

    /** The sink called [sink] lost entries for the reason in [loss], though none of its writes failed. */
    public data class EntriesLost(
        val sink: String,
        val loss: Loss,
        override val text: String,
    ) : LoggerReport

    /** The sink called [sink] met [error] and lost nothing by it, such as a `FileSink` that could not roll its file. */
    public data class SinkTrouble(
        val sink: String,
        val error: ResultError,
        override val text: String,
    ) : LoggerReport

    /**
     * Something other than a sink's write or close threw [throwable]: a message block, a field's `toString()`, a
     * transform.
     *
     * @param sink the sink it was called for; null for what a log call runs itself, such as a message block.
     */
    public data class Threw(
        val sink: String?,
        val throwable: Throwable,
        override val text: String,
    ) : LoggerReport

    /** An entry tagged [tag] was logged without the fields of a [TaggedLogger.fields] block that took too long. */
    public data class FieldsLeftOut(
        val tag: String,
        override val text: String,
    ) : LoggerReport

    /** Why a sink lost entries. */
    public sealed interface Loss {
        /** Its queue of [capacity] entries is full. [SinkHealth.dropped] counts how many it lost. */
        public data class QueueFull(val capacity: Int) : Loss

        /** A close ran out of time with [count] entries still queued. */
        public data class CloseTimedOut(val count: Long) : Loss

        /** The sink was removed and a call into it does not return, so the logger let go of it and [count] entries. */
        public data class Abandoned(val count: Long) : Loss

        /** The log calls of [count] entries failed, the last with [throwable] where it is known: a full stack or heap. */
        public data class LogCallFailed(
            val count: Long,
            val throwable: Throwable?,
        ) : Loss

        /** The sink lost [count] entries it had taken, such as the lines of a log file that was deleted. */
        public data class LostBySink(val count: Long) : Loss

        /** Node.js took lines and then could not write them, for the reason in [error]. */
        public data class NotWritten(val error: SinkError) : Loss
    }
}

/** A [loss] and what a sink's report says of it after the sink's name. */
internal class LossReport(
    val loss: LoggerReport.Loss,
    val says: String,
)
