package com.fromwau.kern.crash.screen

import com.fromwau.kern.dirs.AppId
import com.fromwau.kern.logger.ConfiguredSink
import com.fromwau.kern.logger.Log
import com.fromwau.kern.logger.LogEntry
import com.fromwau.kern.logger.LogLevel
import com.fromwau.kern.logger.LogSink
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.result.assertSuccess
import kotlin.time.Instant

internal fun someApp(
    recentLog: RecentLog? = null,
    showLog: Boolean = true,
): CrashApp = CrashApp(
    id = AppId("com", "fromwau", "echo"),
    ownPackage = "com.fromwau.echo",
    recentLog = recentLog,
    showLog = showLog,
)

/** When the crash of a test was. */
internal val CRASHED_AT = Instant.parse("2027-01-01T22:10:04.512Z")

/** Renders [CRASHED_AT] as a device one hour ahead of UTC does, whatever zone the test runs in. */
internal val TIME_TEXT: (Instant) -> String = { instant ->
    check(instant == CRASHED_AT) { "$instant is not when the crash was" }
    "2027-01-01T23:10:04.512+01:00"
}

internal fun someReport(message: String? = "no \"track\" selected\nat all"): CrashReport = CrashReport(
    app = "echo",
    type = "IllegalStateException",
    message = message,
    where = "com.fromwau.echo.Queue.next(Queue.kt:42)",
    crashedAt = CRASHED_AT,
    trace = "IllegalStateException: no track selected\n\tat com.fromwau.echo.Queue.next(Queue.kt:42)\n",
    recentLog = listOf("INFO bar: up", "WARN bar: slow"),
)

internal fun infoEntry(message: String): LogEntry =
    LogEntry(Instant.fromEpochSeconds(0), "app", LogLevel.INFO, message)

internal fun RecentLog.log(entry: LogEntry) = write(entry, SinkConfig()).assertSuccess()

/** A log that was given [messages] and has room for all of them. */
internal fun recentLogOf(messages: List<String>): RecentLog {
    val recent = RecentLog(lines = messages.size)
    for (message in messages) recent.log(infoEntry(message))
    return recent
}

/** The lines without the time each starts with, which is in the zone of the machine the test runs on. */
internal fun RecentLog.linesWithoutTime(): List<String> = lines().map { it.withoutTime() }

internal fun String.withoutTime(): String = substringAfter(' ')

/** Runs [block] with [sink] added to the app-wide [Log]. */
internal fun withSink(
    sink: LogSink,
    block: () -> Unit,
) {
    Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(sink)) }.assertSuccess()
    try {
        block()
    } finally {
        Log.configure { config -> config.copy(sinks = config.sinks.filter { it.sink !== sink }) }.assertSuccess()
    }
}

/** An exception whose every description throws, as a broken `toString()` override does. */
internal class HostileException : Exception() {
    override val message: String
        get() = throw IllegalStateException("message")

    override fun toString(): String = throw IllegalStateException("toString")
}
