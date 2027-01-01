package com.fromwau.kern.crash.screen

import com.fromwau.kern.text.takeUtf8Bytes
import com.fromwau.kern.text.utf8Size

/**
 * What a crash screen shows of a crash.
 *
 * @property app what the app is called.
 * @property type the class of what was thrown, by its qualified name where the platform keeps one.
 * @property message the message of what was thrown, or null where it had none.
 * @property where the first frame of the trace in the app's own code, or in a library it added, which is where to start
 *   reading. Null where the trace has none, and always on Apple's platforms and the web.
 * @property trace the whole stack trace, causes included. One over 256 KiB is cut in the middle and says so there.
 * @property recentLog the app's last log lines before the crash, oldest first.
 */
public data class CrashReport(
    val app: String,
    val type: String,
    val message: String?,
    val where: String?,
    val trace: String,
    val recentLog: List<String>,
) {
    /** The report as plain text, to copy or send. */
    public fun text(): String = buildString {
        append("$app stopped: $type")
        message?.let { append(": $it") }
        append('\n')
        where?.let { append("at $it\n") }
        append('\n')
        append(trace)
        if (!trace.endsWith('\n')) append('\n')
        if (recentLog.isNotEmpty()) {
            append("\nThe last log lines:\n")
            recentLog.forEach { append(it).append('\n') }
        }
    }
}

/**
 * The report of [thrown], with the log lines kept so far, so flush the log first. A part of [thrown] that throws when
 * it is read says so in its place.
 */
internal fun CrashApp.reportOf(thrown: Throwable): CrashReport = reportOf(
    type = thrown.typeName,
    message = readOr({ "<the message threw ${it.typeName}>" }) { thrown.message },
    where = readOr({ null }) { thrown.firstOwnFrame(ownPackage) },
    trace = readOr({ "${thrown.typeName}: <the stack trace threw ${it.typeName}>" }) { thrown.stackTraceToString() },
)

/** The report of a crash already taken apart, as one of a JavaScript `Error` is, with the log lines kept so far. */
internal fun CrashApp.reportOf(
    type: String,
    message: String?,
    where: String?,
    trace: String,
): CrashReport = CrashReport(
    app = name,
    type = type,
    message = message,
    where = where,
    trace = trace.cutInTheMiddle(),
    recentLog = recentLog?.takeIf { showLog }?.lines().orEmpty(),
)

/**
 * The first frame of this trace in code under [ownPackage], or in a library that is neither kern's nor the platform's;
 * null where there is none, and where the platform keeps its traces as text only.
 */
internal expect fun Throwable.firstOwnFrame(ownPackage: String): String?

/** The name of this throwable's class, with its package where the platform keeps one. */
internal expect val Throwable.typeName: String

// The app's own exception may throw from any of its members, and its crash is still to be reported.
private inline fun <T> readOr(
    instead: (Throwable) -> T,
    read: () -> T,
): T = try {
    read()
} catch (e: Throwable) {
    instead(e)
}

private const val MAX_TRACE_BYTES = 256 * 1024

/** More than the line that stands for the missing part takes. */
private const val CUT_LINE_BYTES = 100

private fun String.cutInTheMiddle(): String {
    val size = utf8Size()
    if (size <= MAX_TRACE_BYTES) return this
    val half = (MAX_TRACE_BYTES - CUT_LINE_BYTES) / 2
    val start = takeUtf8Bytes(half)
    val end = takeLastUtf8Bytes(half)
    val missing = size - start.utf8Size() - end.utf8Size()
    return "$start\n... $missing bytes of the trace cut here ...\n$end"
}

/** The longest end of this text that takes at most [maxBytes] bytes in UTF-8, never cutting a surrogate pair in two. */
private fun String.takeLastUtf8Bytes(maxBytes: Int): String {
    var bytes = 0
    var start = length
    while (start > 0) {
        val step = if (start > 1 && this[start - 1].isLowSurrogate() && this[start - 2].isHighSurrogate()) 2 else 1
        bytes += substring(start - step, start).utf8Size()
        if (bytes > maxBytes) break
        start -= step
    }
    return substring(start)
}
