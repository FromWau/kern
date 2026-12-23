package com.fromwau.kern.logger

import com.fromwau.kern.text.InternalKernApi
import kotlin.concurrent.Volatile
import kotlin.time.Instant

/**
 * Counts [count] entries that the sink whose write or close is running on this thread lost by itself, logged between
 * [from] and [to], as dropped: in its [SinkHealth.dropped] and in the warning that stands in their place. Called
 * from anywhere else, it does nothing.
 */
@InternalKernApi
public fun reportDroppedBySink(count: Long, from: Instant, to: Instant) {
    if (count > 0) currentWriter?.droppedBySink(Gap(count, from, to))
}

/**
 * Reports that [what] threw [thrown] while the sink whose write or close runs on this thread rendered an entry, such
 * as `field "count": its toString() threw`: with the stack trace, to standard error and as an error entry to every
 * other sink, once per [what] and kind of throw for that sink, and for at most 64 of them per sink. Called from
 * anywhere else, it writes to standard error alone, every time, and straight there: [reportFailuresTo] does not
 * reach it.
 */
@InternalKernApi
public fun reportRenderingThrew(what: String, thrown: Throwable) {
    val writer = currentWriter
    if (writer != null) return writer.renderingThrew(what, thrown)
    reportUnowned("$INTERNAL_TAG: could not render $what\n${thrown.stackTraceOrPlaceholder()}")
}

/**
 * Says on standard error that the sink whose write or close runs on this thread [met] something the app should know of
 * though no entry failed, such as `could not roll its file`. Each call writes a line, so the sink calls it once per
 * trouble. Called from anywhere else, it writes there too, as [reportRenderingThrew] does.
 */
@InternalKernApi
public fun reportBySink(met: String) {
    val writer = currentWriter
    if (writer != null) return writer.owner.reportFailure("sink \"${writer.name}\" $met")
    reportUnowned("$INTERNAL_TAG: a sink $met")
}

/** A sink with settings of its own, which [Logger.configure] checks together with its capacity and its failures. */
@InternalKernApi
public interface CheckedSink : LogSink {
    /** What is impossible about them, the reason of a [ConfigError.Invalid]; null for nothing. */
    public val settingsProblem: String?
}

// Null for standard error rather than that function, so that this file needs no initializer: a sink made on a full
// stack comes here first.
@Volatile
private var unownedReport: ((String) -> Unit)? = null

private fun reportUnowned(message: String) = unownedReport?.invoke(message) ?: reportToStandardErrorOrDrop(message)

/**
 * For kern's own tests: runs [block] with what [reportRenderingThrew] and [reportBySink] write outside a sink's write
 * or close sent to [report], not standard error.
 */
@InternalKernApi
public fun <T> withRenderingReportsTo(report: (String) -> Unit, block: () -> T): T {
    val previous = unownedReport
    unownedReport = report
    try {
        return block()
    } finally {
        unownedReport = previous
    }
}

/**
 * Renders an entry as one line in [format], without its line break, the way the built-in sinks do: as text when a
 * [format] of the app's throws, which is reported, and reduced to its message when the entry cannot be read. A
 * [LogFormat.JSON] line is one JSON object then too. The local zone of a
 * [LogFormat.TEXT] line is looked up once, on the first entry.
 */
@InternalKernApi
public fun lineRenderer(format: LogFormat): (entry: LogEntry, timestamp: Timestamp) -> String {
    if (!hasMadeLogger) makeRoomForLogger()
    val localClock by lazy(LazyThreadSafetyMode.PUBLICATION) { systemLocalClock() }
    return { entry, timestamp -> entry.orReducedLine { render(format, localClock, timestamp) } }
}

/** Whether an entry at this level reaches a sink set to [threshold], ranked by severity as the logger ranks it. */
@InternalKernApi
public fun LogLevel.reaches(threshold: LogLevel): Boolean = severity >= threshold.severity

/**
 * For kern's own tests: sends this logger's one-line reports of its own failures to [report], not standard error. A
 * [reportRenderingThrew] outside a sink's write or close still goes to standard error.
 */
@InternalKernApi
public fun Logger.reportFailuresTo(report: (String) -> Unit) {
    this.report = report
}
