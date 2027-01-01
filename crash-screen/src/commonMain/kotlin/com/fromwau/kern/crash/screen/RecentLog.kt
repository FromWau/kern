package com.fromwau.kern.crash.screen

import com.fromwau.kern.logger.LogEntry
import com.fromwau.kern.logger.LogFormat
import com.fromwau.kern.logger.LogSink
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.logger.SinkError
import com.fromwau.kern.logger.THROWABLE_SUBJECT
import com.fromwau.kern.logger.Timestamp
import com.fromwau.kern.logger.fieldText
import com.fromwau.kern.logger.lineRenderer
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Ok
import com.fromwau.kern.terminal.escapeControls
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.update

/**
 * A log sink that keeps the newest entries in memory, one text each, for a crash report to show what led up to the
 * crash. Each reads as a [LogFormat.TEXT] line, which starts with the entry's local time, but has only the name and
 * message of a throwable, not its stack trace. An entry whose message has line breaks keeps them.
 *
 * ```kotlin
 * val recentLog = RecentLog()
 * Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(recentLog, SinkConfig(level = LogLevel.DEBUG))) }
 *     .onError { error -> Log.tag("App").w(error) { "no log lines for a crash report" } }
 * ```
 *
 * Pass it to [CrashApp] as well.
 *
 * @param lines how many entries to keep; zero or less keeps none.
 */
@OptIn(ExperimentalAtomicApi::class)
public class RecentLog(lines: Int = 40) : LogSink {
    private val room = lines.coerceAtLeast(0)
    private val kept = AtomicReference<List<String>>(emptyList())
    private val render = lineRenderer(LogFormat.TEXT)

    override val name: String = "recent"

    override fun write(
        entry: LogEntry,
        config: SinkConfig,
    ): EmptyResult<SinkError> {
        val line = entry.line()
        kept.update { (it + line).takeLast(room) }
        return Ok(Unit)
    }

    /**
     * The entries kept, each as text, oldest first. A logger hands its entries to a sink a moment after they were
     * logged, so flush it first to have them all.
     */
    public fun lines(): List<String> = kept.load()

    /** The line a log file has for this entry, with what was thrown in brackets in place of its stack trace. */
    private fun LogEntry.line(): String {
        val line = render(copy(throwable = null), Timestamp.On)
        return throwable?.let { "$line (${fieldText(it, THROWABLE_SUBJECT).escapeControls()})" } ?: line
    }
}
