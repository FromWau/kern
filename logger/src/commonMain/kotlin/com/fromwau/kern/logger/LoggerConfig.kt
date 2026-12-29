package com.fromwau.kern.logger

/**
 * What a [Logger] sends its entries to, and at which settings, changed with [Logger.configure].
 *
 * ```kotlin
 * Log.configure { config ->
 *     config.copy(sinks = config.sinks.map { it.copy(config = it.config.copy(level = LogLevel.DEBUG)) })
 * }.onError { error -> Log.tag("App").w(error) { "keeping the old levels" } }
 * ```
 *
 * @param sinks every sink with its settings, in the order each entry reaches them. Names must be unique within the
 *   list.
 * @param onReport gets each [LoggerReport] about the logger's own trouble in place of the lines on standard error; null
 *   for those lines. It is called as often as they are written: once for a sink that keeps failing, not once per entry.
 *   It runs where the trouble is met, on a sink's worker or in a log call, and possibly on several threads at once, so
 *   keep it short, and do not flush or close the logger in it: where a sink's worker reports, that is refused. It may
 *   log: what its own log calls cause is written to standard error. When it throws, the logger writes both the report
 *   and the throw there. It hears of every sink of the logger, those removed and not yet closed included.
 */
public data class LoggerConfig(
    val sinks: List<ConfiguredSink> = listOf(ConfiguredSink(PlatformSink())),
    val onReport: ((LoggerReport) -> Unit)? = null,
)

/**
 * One sink in a [LoggerConfig], with the settings it writes at. A sink object that stays in the list across a
 * [Logger.configure] keeps its queue and health, and takes the [config] of its new entry from the next entry logged.
 *
 * ```kotlin
 * Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(StderrSink(), SinkConfig(level = LogLevel.DEBUG))) }
 *     .onError { error -> Log.tag("App").w(error) { "no debug output" } }
 * ```
 *
 * With [transform] you change or skip entries for this sink alone, such as to keep personal data out of a file:
 *
 * ```kotlin
 * val redacted = ConfiguredSink(file) { entry ->
 *     if (entry.tag == "payment") null else entry.copy(fields = entry.fields - "email")
 * }
 * ```
 *
 * [transform] runs on the sink's worker, one entry at a time, so it may block. It sees each entry the sink's level
 * takes, by the level and tag it was logged with, those already queued when you set it included. It sees an entry once,
 * however often the sink retries it: one whose write failed before you set it is sent again unchanged. It never sees
 * the logger's warnings about entries this sink dropped.
 *
 * When it throws, the entry is not sent, so nothing you meant to remove gets out. The entry counts as dropped, and the
 * throw is logged with its stack trace, once per exception class. That text goes to standard error and the other
 * sinks, so put nothing you remove in it. A throwable's own text is not in [LogEntry.message]: replace
 * [LogEntry.throwable] and [LogEntry.error] too when they may hold what you remove.
 *
 * An entry [transform] logs goes to every other sink, never back to this one. When two sinks have a [transform] that
 * logs, each entry of one makes the other log again, without end: turn the tag it logs under off for one of them.
 *
 * @param sink where the entries go.
 * @param config the level, tags and timestamp the sink takes entries at.
 * @param transform returns the entry the sink is to write, or null or one at [LogLevel.OFF] to skip it, which counts
 *   as no loss; null for no change.
 */
public data class ConfiguredSink(
    val sink: LogSink,
    val config: SinkConfig = SinkConfig(),
    val transform: ((entry: LogEntry) -> LogEntry?)? = null,
)
