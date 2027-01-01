package com.fromwau.kern.crash.screen

import com.fromwau.kern.text.takeUtf8Bytes
import com.fromwau.kern.text.utf8Size
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The most bytes [toSavedText] gives, in UTF-8, so a store need not read more. */
internal const val MAX_SAVED_BYTES = 4 * 1024 * 1024

// JSON takes up to six bytes for one of text. These and the trace, which its report bounds, stay below the limit so.
private const val MAX_TEXT_BYTES = 16 * 1024
private const val MAX_LOG_BYTES = 256 * 1024

private const val VERSION = 1

/** A [CrashReport] as a store writes it. Raise [VERSION] for a change an older or newer app would misread. */
@Serializable
private class SavedReport(
    val version: Int,
    val app: String,
    val type: String,
    val message: String?,
    val where: String?,
    val trace: String,
    val recentLog: List<String>,
)

private val json = Json { ignoreUnknownKeys = true }

/** This report as the JSON a store keeps, each long text but the trace cut, and of a long log the newest lines. */
internal fun CrashReport.toSavedText(): String = json.encodeToString(
    SavedReport.serializer(),
    SavedReport(
        version = VERSION,
        app = app.cut(),
        type = type.cut(),
        message = message?.cut(),
        where = where?.cut(),
        trace = trace,
        recentLog = recentLog.newestThatFit(),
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
        trace = saved.trace,
        recentLog = saved.recentLog,
    )
}

private fun String.cut(): String =
    if (utf8Size() <= MAX_TEXT_BYTES) this else takeUtf8Bytes(MAX_TEXT_BYTES) + " ... cut here"

private fun List<String>.newestThatFit(): List<String> {
    var left = MAX_LOG_BYTES
    return asReversed()
        .asSequence()
        .map { it.cut() }
        .takeWhile { line ->
            // One more for the line's end, so that empty lines run out as well.
            left -= line.utf8Size() + 1
            left >= 0
        }
        .toList()
        .asReversed()
}
