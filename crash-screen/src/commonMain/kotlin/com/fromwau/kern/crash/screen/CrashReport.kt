package com.fromwau.kern.crash.screen

import com.fromwau.kern.text.takeUtf8Bytes
import com.fromwau.kern.text.utf8Size
import kotlin.time.Instant

/**
 * What a crash screen shows of a crash.
 *
 * The report of a crash takes at most 256 KiB as [text], in UTF-8. Of a larger one the start of the message, the start
 * of the trace with its last cause or its end, and the newest log lines are kept, and each cut says what is missing.
 *
 * @property app what the app is called.
 * @property type the class of what was thrown, by its qualified name where the platform keeps one.
 * @property message the message of what was thrown, or null where it had none.
 * @property where the first frame of the trace in the app's own code, or in a library it added, which is where to start
 *   reading. Frames of kern, klap and kortex are passed over, as those of the platform, Kotlin and Compose are. Where
 *   what was thrown has no such frame it is the first one of its causes, as Android wraps what an activity throws in
 *   `onCreate`. Null where none has one, and always on Apple's platforms and the web.
 * @property crashedAt when the crash was caught, or for a report you make yourself when you called [reportOf]. Null
 *   where that is not known, as where the app had no memory left to read the clock. [text] and [CrashScreen] give it as
 *   local time like a log line, in the zone that the process showing it found when it first needed one.
 * @property trace the stack trace, causes included.
 * @property recentLog the app's last log lines before the crash, oldest first.
 */
public data class CrashReport(
    val app: String,
    val type: String,
    val message: String?,
    val where: String?,
    val crashedAt: Instant?,
    val trace: String,
    val recentLog: List<String>,
) {
    /** The report as plain text, to copy or send. */
    public fun text(): String = text(localTime)

    /** [text] with [crashedAt] as [timeText] renders it. */
    internal fun text(timeText: (Instant) -> String): String = buildString {
        append("$app stopped: $type")
        message?.let { append(": $it") }
        append('\n')
        where?.let { append("at $it\n") }
        timeOrNull(timeText)?.let { append("on $it\n") }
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
 * Makes the report of a crash, for an app that catches its crashes and shows a [CrashScreen] itself.
 *
 * It holds the type and message of [thrown], its stack trace with the causes, the first frame in this app's own code
 * or a library it added, the time of this call, and the lines its [CrashApp.recentLog] keeps, unless
 * [CrashApp.showLog] is false.
 *
 * Flush your logger first, or the last lines before the crash can be missing:
 *
 * ```kotlin
 * try {
 *     runApp()
 * } catch (thrown: Throwable) {
 *     val _ = Log.flush(1.seconds)
 *     showInMyWindow(app.reportOf(thrown))
 * }
 * ```
 *
 * @param thrown what the app crashed on. Where its message or its stack trace throws when read, the report says so in
 *   that place.
 */
public fun CrashApp.reportOf(thrown: Throwable): CrashReport = reportOf(thrown, nowOrNull())

/** [reportOf] for a crash caught at [crashedAt], which is earlier than now where the log was flushed in between. */
internal fun CrashApp.reportOf(
    thrown: Throwable,
    crashedAt: Instant?,
): CrashReport = reportOf(
    type = thrown.typeName,
    message = readOr({ "<the message threw ${it.typeName}>" }) { thrown.message },
    where = readOr({ null }) { thrown.firstOwnFrame(ownPackage) },
    crashedAt = crashedAt,
    trace = readOr({ "${thrown.typeName}: <the stack trace threw ${it.typeName}>" }) { thrown.stackTraceToString() },
)

/** The report of a crash already taken apart, as one of a JavaScript `Error` is, with the log lines kept so far. */
internal fun CrashApp.reportOf(
    type: String,
    message: String?,
    where: String?,
    crashedAt: Instant?,
    trace: String,
): CrashReport = CrashReport(
    app = name,
    type = type,
    message = message,
    where = where,
    crashedAt = crashedAt,
    trace = trace,
    recentLog = recentLog?.takeIf { showLog }?.lines().orEmpty(),
).bounded()

/**
 * The first frame in code under [ownPackage], or in a library that is neither the platform's nor one of kern, klap and
 * kortex: of this throwable, or else of its nearest cause that has one. Null where there is none, and where the
 * platform keeps its traces as text only.
 */
internal expect fun Throwable.firstOwnFrame(ownPackage: String): String?

/** The name of this throwable's class, with its package where the platform keeps one. */
internal expect val Throwable.typeName: String

// The app's own exception may throw from any of its members, and its crash is still to be reported.
internal inline fun <T> readOr(
    instead: (Throwable) -> T,
    read: () -> T,
): T = try {
    read()
} catch (e: Throwable) {
    instead(e)
}

private const val MAX_REPORT_BYTES = 256 * 1024

// The most each part may take of a report that is over the limit; the trace gets what the others leave.
private const val MAX_NAME_BYTES = 1024
private const val MAX_MESSAGE_BYTES = 16 * 1024
private const val MAX_LINE_BYTES = 4 * 1024
private const val MAX_LOG_BYTES = 64 * 1024

/** At least what a note of something cut takes. */
private const val NOTE_BYTES = 64

/** The most bytes the text of this report takes, in whatever zone it is read. */
private fun CrashReport.mostBytes(): Int = text(longestTime).utf8Size()

private fun CrashReport.bounded(): CrashReport {
    if (mostBytes() <= MAX_REPORT_BYTES) return this
    val withoutTrace = copy(
        app = app.startWithin(MAX_NAME_BYTES),
        type = type.startWithin(MAX_NAME_BYTES),
        message = message?.startWithin(MAX_MESSAGE_BYTES),
        where = where?.startWithin(MAX_NAME_BYTES),
        trace = "",
        recentLog = recentLog.newestWithin(MAX_LOG_BYTES),
    )
    // A trace repeats the message ahead of its frames, where a huge one would leave them no room.
    val shortened = message?.let(trace::shortening) ?: trace
    return withoutTrace.copy(
        trace = shortened.cutInTheMiddle(MAX_REPORT_BYTES - withoutTrace.mostBytes()),
    )
}

/** This trace with [message] cut wherever it stands, as the report's own message is. */
private fun String.shortening(message: String): String {
    val short = message.startWithin(MAX_MESSAGE_BYTES)
    if (short == message) return this
    val trace = this
    // Not String.replace: on Kotlin/JS it makes a RegExp of the whole message, which throws for a huge one.
    return buildString {
        var from = 0
        var at = trace.indexOf(message)
        while (at >= 0) {
            append(trace.substring(from, at)).append(short)
            from = at + message.length
            at = trace.indexOf(message, from)
        }
        append(trace.substring(from))
    }
}

/** This text if it takes at most [maxBytes] in UTF-8, or else its start and how much is missing. */
private fun String.startWithin(maxBytes: Int): String {
    val size = utf8Size()
    if (size <= maxBytes) return this
    val start = takeUtf8Bytes(maxBytes - NOTE_BYTES)
    return "$start ... ${size - start.utf8Size()} bytes cut here ..."
}

/** The newest of these lines that take at most [maxBytes] together, each cut by itself first. */
private fun List<String>.newestWithin(maxBytes: Int): List<String> {
    var bytes = NOTE_BYTES
    val newest = map { it.startWithin(MAX_LINE_BYTES) }.takeLastWhile { line ->
        bytes += line.utf8Size() + 1
        bytes <= maxBytes
    }
    val missing = size - newest.size
    return if (missing == 0) newest else listOf("... $missing older lines cut here ...") + newest
}

/**
 * This trace if it takes at most [maxBytes], or else its start with its last cause, or with its end where that holds
 * the last cause or there is none.
 */
private fun String.cutInTheMiddle(maxBytes: Int): String {
    if (utf8Size() <= maxBytes) return this
    val half = (maxBytes - NOTE_BYTES) / 2
    val start = takeUtf8Bytes(half)
    val tailAt = length - takeLastUtf8Bytes(half).length
    val causeAt = lastIndexOf("\nCaused by: ") + 1
    val endAt = if (causeAt in start.length until tailAt) causeAt else tailAt
    val missing = substring(start.length, endAt).utf8Size()
    return "$start\n... $missing bytes cut here ...\n${substring(endAt).startWithin(half)}"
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
