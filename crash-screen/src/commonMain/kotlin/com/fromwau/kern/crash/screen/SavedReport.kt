package com.fromwau.kern.crash.screen

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The most bytes a store reads. A report of 256 KiB stays below it in JSON, which takes up to six bytes for one. */
internal const val MAX_SAVED_BYTES = 2 * 1024 * 1024

private const val VERSION = 1

/** A [CrashReport] as a store writes it. Raise [VERSION] for a change an older or newer app would misread. */
@Serializable
private class SavedReport(
    val version: Int,
    val app: String,
    val type: String,
    val message: String?,
    val where: String?,
    val crashedAt: String? = null,
    val trace: String,
    val recentLog: List<String>,
)

private val json = Json { ignoreUnknownKeys = true }

/** This report as the JSON a store keeps. */
internal fun CrashReport.toSavedText(): String = json.encodeToString(
    SavedReport.serializer(),
    SavedReport(
        version = VERSION,
        app = app,
        type = type,
        message = message,
        where = where,
        crashedAt = portableTimeOrNull(),
        trace = trace,
        recentLog = recentLog,
    ),
)

/** The report [toSavedText] made [text] of, or null where it is none, or one of another version. */
internal fun savedReportOrNull(text: String): CrashReport? {
    val saved = try {
        json.decodeFromString(SavedReport.serializer(), text)
    } catch (_: IllegalArgumentException) {
        return null
    }
    if (saved.version != VERSION) return null
    return CrashReport(
        app = saved.app,
        type = saved.type,
        message = saved.message,
        where = saved.where,
        crashedAt = saved.crashedAt?.instantOrNull(),
        trace = saved.trace,
        recentLog = saved.recentLog,
    )
}
