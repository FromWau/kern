package com.fromwau.kern.logger

import kotlin.jvm.JvmField

/**
 * How severe one entry is, and the threshold a sink's [SinkConfig.level] measures it against.
 *
 * An entry reaches a sink when its level is at or above the sink's, so a sink at `INFO` takes [INFO], [WARN],
 * [ERROR] and [WTF] and skips [DEBUG] and [VERBOSE]. [SinkConfig.tags] sets another level for the entries of a tag.
 * Declaration order is the ranking.
 */
public enum class LogLevel(
    @JvmField
    internal val severity: Int,
) {
    /** Detail for tracing a run step by step. */
    VERBOSE(Severity.VERBOSE),

    /** Detail for a developer looking into a problem. */
    DEBUG(Severity.DEBUG),

    /** What the program is doing, at the level a user or operator follows. */
    INFO(Severity.INFO),

    /** Something unexpected that the program recovered from. */
    WARN(Severity.WARN),

    /** A failure the program could not recover from in this operation. */
    ERROR(Severity.ERROR),

    /** A failure that should never happen. Logcat shows it as ASSERT, the unified log as FAULT. */
    WTF(Severity.WTF),

    /** As a sink's level, takes nothing. An entry logged at `OFF` is discarded. */
    OFF(Severity.OFF),
}

/** The severity of each [LogLevel], for a log call that has no room to ask its level for it. */
internal object Severity {
    const val VERBOSE = 0
    const val DEBUG = 1
    const val INFO = 2
    const val WARN = 3
    const val ERROR = 4
    const val WTF = 5
    const val OFF = 6
}
