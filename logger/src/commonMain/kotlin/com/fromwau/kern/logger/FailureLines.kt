package com.fromwau.kern.logger

/** Stands in for a report no part of which could be made ready to write. */
private const val UNREADABLE_REPORT = "$INTERNAL_TAG: a failure was reported that could not be written out"

/**
 * The logger's own [message] as it goes to standard error, under the rule of a text entry: indented after its first
 * line and [escape]d. When that throws, as on a full stack or heap, the start of [message] that needs no escape.
 */
internal fun failureLines(
    message: String,
    escape: (String) -> String = { it.escapedLines().trimEnd('\n').indented() },
): String = try {
    escape(message)
} catch (_: Throwable) {
    message.plainStart()
}

// Calls next to nothing, as there may be hardly any stack or heap left.
private fun String.plainStart(): String = try {
    var end = 0
    while (end < length && this[end] in ' '..'~') end++
    substring(0, end)
} catch (_: Throwable) {
    UNREADABLE_REPORT
}
