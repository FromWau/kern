package com.fromwau.kern.crash.screen

import com.fromwau.kern.logger.Log
import kotlin.time.Duration.Companion.seconds

/** Keeps the report of the newest crash until it was shown, also past the end of the process. */
internal interface ReportStore {
    /** Keeps [report] in place of the one before; false where it could not. A very long text in it is cut. */
    fun save(report: CrashReport): Boolean

    /** The report kept, or null where there is none. One that cannot be understood is deleted. */
    fun load(): CrashReport?

    /** Deletes the report kept, if any. */
    fun clear()
}

/** A crash as it is to be shown, and whether a store kept it for the next start as well. */
internal class RecordedCrash(val report: CrashReport, val isSaved: Boolean)

/**
 * Flushes the log for at most a second, builds the report with the log lines that gave, and saves it in [store].
 *
 * Nothing thrown on the way gets out, running out of memory included, as it would hide the crash: each step goes on
 * without the one before. Where [report] throws, a report saying so takes its place.
 */
internal fun recordCrash(
    store: ReportStore,
    report: () -> CrashReport,
): RecordedCrash {
    try {
        val _ = Log.flush(1.seconds)
    } catch (_: Throwable) {
        // A report with fewer log lines is still one.
    }
    val built = try {
        report()
    } catch (e: Throwable) {
        reportWithout(e)
    }
    val isSaved = try {
        store.save(built)
    } catch (_: Throwable) {
        false
    }
    return RecordedCrash(built, isSaved)
}

private fun reportWithout(thrown: Throwable): CrashReport = try {
    bareReport.copy(trace = "<building the report threw ${thrown.typeName}>")
} catch (_: Throwable) {
    bareReport
}

// Built ahead, as there may be no memory left to build one.
private val bareReport = CrashReport(
    app = "The app",
    type = "unknown crash",
    message = null,
    where = null,
    trace = "<building the report threw>",
    recentLog = emptyList(),
)
