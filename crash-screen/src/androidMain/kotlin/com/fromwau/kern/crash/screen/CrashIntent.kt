package com.fromwau.kern.crash.screen

import android.content.Intent

private const val CRASHED_PROCESS = "crashedProcess"
private const val APP = "app"
private const val TYPE = "type"
private const val MESSAGE = "message"
private const val WHERE = "where"
private const val CRASHED_AT = "crashedAt"
private const val TRACE = "trace"
private const val RECENT_LOG = "recentLog"

// Together far below the 1 MB that all binder calls of a process share, at two bytes a character.
private const val MAX_TRACE = 32_000
private const val MAX_TEXT = 2_000
private const val MAX_LOG_LINES = 40
private const val MAX_LOG_LINE = 500

internal fun Intent.putCrashedProcess(pid: Int): Intent = putExtra(CRASHED_PROCESS, pid)

/** The process that crashed, or null where the intent names none. */
internal fun Intent.crashedProcessOrNull(): Int? = getIntExtra(CRASHED_PROCESS, 0).takeIf { it > 0 }

/** Hands over a report no file holds in full, as on a full disk, with its long parts cut. */
internal fun Intent.putUnsavedReport(report: CrashReport) {
    val _ = putExtra(APP, report.app.take(MAX_TEXT))
        .putExtra(TYPE, report.type.take(MAX_TEXT))
        .putExtra(MESSAGE, report.message?.take(MAX_TEXT))
        .putExtra(WHERE, report.where?.take(MAX_TEXT))
        .putExtra(CRASHED_AT, report.portableTimeOrNull())
        .putExtra(TRACE, report.trace.take(MAX_TRACE))
        .putExtra(RECENT_LOG, report.recentLog.takeLast(MAX_LOG_LINES).map { it.take(MAX_LOG_LINE) }.toTypedArray())
}

internal fun Intent.unsavedReportOrNull(): CrashReport? {
    return CrashReport(
        app = getStringExtra(APP) ?: return null,
        type = getStringExtra(TYPE) ?: return null,
        message = getStringExtra(MESSAGE),
        where = getStringExtra(WHERE),
        crashedAt = getStringExtra(CRASHED_AT)?.instantOrNull(),
        trace = getStringExtra(TRACE) ?: return null,
        recentLog = getStringArrayExtra(RECENT_LOG).orEmpty().toList(),
    )
}
