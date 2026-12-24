@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.ResultError
import com.fromwau.kern.text.InternalKernApi
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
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
 * Reports that the sink whose write or close runs on this thread [met] something the app should know of though no entry
 * failed, such as `could not roll its file`, because of [error]. Each call writes a line, so the sink calls it once per
 * trouble. Called from anywhere else, it writes to standard error, as [reportRenderingThrew] does.
 */
@InternalKernApi
public fun reportBySink(met: String, error: ResultError) {
    val writer = currentWriter
    if (writer != null) {
        return writer.owner.reportFailure("sink \"${writer.name}\" $met") { text ->
            LoggerReport.SinkTrouble(writer.name, error, text)
        }
    }
    reportUnowned("$INTERNAL_TAG: a sink $met")
}

/**
 * Where [reportUnowned] writes; null for standard error. In an object, so that this file needs no initializer: a sink
 * made on a full stack comes here first, before everything else a logger needs is loaded.
 */
internal object UnownedReport {
    val to = AtomicReference<((String) -> Unit)?>(null)
}

/** Reports that text lines are stamped in UTC, as [message] says, for the sink that renders one, because of [thrown]. */
internal fun reportUnreadableZone(message: String, thrown: Throwable) {
    val writer = currentWriter ?: return reportUnowned("$INTERNAL_TAG: $message")
    writer.owner.reportFailure(message) { LoggerReport.SinkTrouble(writer.name, Thrown(thrown), it) }
}

private fun reportUnowned(message: String) =
    UnownedReport.to.load()?.invoke(message) ?: reportToStandardErrorOrDrop(message)

/**
 * For kern's own tests: runs [block] with what [reportRenderingThrew] and [reportBySink] write outside a sink's write
 * or close sent to [report], not standard error.
 */
@InternalKernApi
public fun <T> withRenderingReportsTo(report: (String) -> Unit, block: () -> T): T {
    val previous = UnownedReport.to.exchange(report)
    try {
        return block()
    } finally {
        UnownedReport.to.store(previous)
    }
}

/**
 * Renders an entry as one line in [format], without its line break, the way the built-in sinks do: as text when a
 * [format] of the app's throws, which is reported, and reduced to its message when the entry cannot be read. A
 * [LogFormat.JSON] line is one JSON object then too. The local zone of a [LogFormat.TEXT] line is looked up once, on
 * the first entry.
 */
@InternalKernApi
public fun lineRenderer(format: LogFormat): (entry: LogEntry, timestamp: Timestamp) -> String {
    val render = renderer(format, isStyled = false)
    return { entry, timestamp -> render(entry, timestamp).toString() }
}

/** [lineRenderer] for a console: the line keeps the styles its [format] gave it. */
internal fun styledRenderer(format: LogFormat): (entry: LogEntry, timestamp: Timestamp) -> CharSequence =
    renderer(format, isStyled = true)

private fun renderer(
    format: LogFormat,
    isStyled: Boolean,
): (entry: LogEntry, timestamp: Timestamp) -> CharSequence {
    if (!hasMadeLogger) makeRoomForLogger()
    val localClock by lazy(LazyThreadSafetyMode.PUBLICATION) { systemLocalClock() }
    return { entry, timestamp -> entry.orReducedLine { render(format, localClock, timestamp, isStyled) } }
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
    this.report.store(report)
}
