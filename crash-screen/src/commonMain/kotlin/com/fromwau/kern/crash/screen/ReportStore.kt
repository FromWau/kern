package com.fromwau.kern.crash.screen

import com.fromwau.kern.logger.Log
import kotlin.time.Duration.Companion.seconds

/** Keeps the report of the newest crash until it was shown, also past the end of the process. */
internal interface ReportStore {
    /** Keeps [report] in place of the one before; false where it could not. */
    fun save(report: CrashReport): Boolean

    /** The report kept, or null where there is none. One that cannot be understood is deleted. */
    fun load(): CrashReport?

    /** Deletes the report kept, if any. */
    fun clear()
}

/** A crash as it is to be shown, and whether a store kept it for the next start as well. */
internal class RecordedCrash(val report: CrashReport, val isSaved: Boolean)

/**
 * Flushes the log for at most a second, builds the report of [thrown] with the log lines that gave, and saves it in
 * [store].
 *
 * Nothing thrown on the way gets out, running out of memory included, as it would hide the crash: each step goes on
 * without the one before. Where the report cannot be built, a bare one with the app's name and the type of [thrown]
 * takes its place.
 */
internal fun CrashApp.recordCrash(
    store: ReportStore,
    thrown: Throwable,
): RecordedCrash = record(store, type = { thrown.typeName }, report = { reportOf(thrown) })

/** [recordCrash] of a crash that is no [Throwable], such as a JavaScript `Error`, which [report] takes apart. */
internal fun CrashApp.recordCrash(
    store: ReportStore,
    type: () -> String,
    report: () -> CrashReport,
): RecordedCrash = record(store, type, report)

// Inline, as making a lambda takes memory, outside of every catch here.
private inline fun CrashApp.record(
    store: ReportStore,
    type: () -> String,
    report: () -> CrashReport,
): RecordedCrash {
    // First, as the report itself may take the memory that is left.
    val bare = try {
        RecordedCrash(bareCrash.report.copy(type = type()), isSaved = false)
    } catch (_: Throwable) {
        bareCrash
    }
    try {
        val _ = Log.flush(1.seconds)
    } catch (_: Throwable) {
        // A report with fewer log lines is still one.
    }
    val built = try {
        report()
    } catch (_: Throwable) {
        bare.report
    }
    val isSaved = try {
        store.save(built)
    } catch (_: Throwable) {
        false
    }
    return try {
        RecordedCrash(built, isSaved)
    } catch (_: Throwable) {
        bare
    }
}

/** What [recordCrash] answers for the app called [name] where there is no memory for anything else. */
internal fun bareCrashOf(name: String): RecordedCrash {
    // What reads a type is loaded here, as on a full heap it would fail to load.
    val _ = IllegalStateException().typeName
    return RecordedCrash(
        CrashReport(
            app = name,
            type = "unknown crash",
            message = null,
            where = null,
            trace = "<the report could not be built>",
            recentLog = emptyList(),
        ),
        isSaved = false,
    )
}
