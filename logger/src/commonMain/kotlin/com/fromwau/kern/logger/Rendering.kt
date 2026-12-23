package com.fromwau.kern.logger

import com.fromwau.kern.result.ResultError
import com.fromwau.kern.terminal.escapeControls
import com.fromwau.kern.text.InternalKernApi
import com.fromwau.kern.text.takeWhole
import com.fromwau.kern.text.wellFormed
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.format
import kotlinx.datetime.format.DateTimeComponents
import kotlinx.datetime.format.char
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private const val LEVEL_COLUMN = 7
private const val TAG_COLUMN = 35

/** How much of its message an entry keeps that could not be rendered, as for want of memory for all of it. */
private const val REDUCED_CHARS = 1_000

/** Starts every line of a text entry after its first, so a line that starts at the margin starts an entry. */
private const val INDENT = "    "

// Defaults are dropped from the output, so an entry without fields or a throwable stays a short line.
private val json = Json

/**
 * The wire shape of a [LogFormat.JSON] line. [LogEntry] stays free of serialization so a consumer is not
 * forced to make their own [Throwable] serializable; the stack trace is rendered to text here instead.
 */
@Serializable
private data class JsonLine(
    @SerialName("timestamp") val timestamp: String,
    @SerialName("tag") val tag: String,
    @SerialName("level") val level: String,
    @SerialName("message") val message: String,
    @SerialName("fields") val fields: JsonObject = JsonObject(emptyMap()),
    @SerialName("stackTrace") val stackTrace: String? = null,
    @SerialName("error") val error: String? = null,
)

internal object TextFormat : LogFormat {
    private val localClock by lazy(LazyThreadSafetyMode.PUBLICATION) { systemLocalClock() }

    override fun render(entry: LogEntry): String = entry.toTextLine(localClock)

    override fun toString(): String = "TEXT"
}

internal object JsonFormat : LogFormat {
    override fun render(entry: LogEntry): String = entry.toJsonLine()

    override fun toString(): String = "JSON"
}

/** This entry in [format], or as text when a format that is not kern's throws, which is reported. */
internal fun LogEntry.render(
    format: LogFormat,
    localClock: LocalClock,
    timestamp: Timestamp,
): String {
    if (format == LogFormat.TEXT) return toTextLine(localClock, timestamp)
    return try {
        format.render(this)
    } catch (e: Throwable) {
        reportRenderingThrew("the entry: its LogFormat threw", e)
        toTextLine(localClock, timestamp)
    }
}

internal fun LogEntry.toTextLine(localClock: LocalClock, timestamp: Timestamp = Timestamp.On): String = buildString {
    if (timestamp == Timestamp.On) {
        val instant = this@toTextLine.timestamp
        append(instant.format(TEXT_TIMESTAMP, localClock.offsetAt(instant)))
        append(' ')
    }
    append(level.name.padEnd(LEVEL_COLUMN))
    append(' ')
    append(tag.take(TAG_COLUMN).escaped())
    append(" - ")
    append(escapedBody().indented())
}

// A JSON escape keeps a lone surrogate exactly, and a JSON reader gets the original string back.
internal fun LogEntry.toJsonLine(): String =
    jsonLine().wellFormed { "\\u${it.code.toString(16).padStart(4, '0')}" }

/** [body] with every control code escaped; the line breaks left are the message's own and those of the stack trace. */
private fun LogEntry.escapedBody(): String = buildString {
    append(message.escaped(keepLayout = true))
    append(details { it.escaped() })
    throwable?.let {
        append('\n')
        append(it.safeStackTrace().escapedLines())
    }
}

/** A stack trace, or text that ends in one, with every control code but its line breaks and tabs escaped. */
internal fun String.escapedLines(): String =
    // The JVM on Windows ends each line of a stack trace with both.
    replace("\r\n", "\n").trimEnd('\n').escaped(keepLayout = true)

internal fun String.indented(): String = replace("\n", "\n$INDENT")

// Lone surrogates go first: escapeControls() would spell each as the three octal bytes of a replacement character.
private fun String.escaped(keepLayout: Boolean = false): String = wellFormed().escapeControls(keepLayout)

/** The message, fields and error, then the stack trace on the lines below, for a log that keeps its entries apart. */
internal fun LogEntry.body(): String = orReduced {
    buildString {
        append(message)
        append(details { it })
        throwable?.let {
            append('\n')
            append(it.safeStackTrace())
        }
    }
}

/** The message followed by its fields and its error, for a log that takes the stack trace separately. */
internal fun LogEntry.summary(): String = orReduced { message + details { it } }

/**
 * What [render] returns, or the start of the message alone when it throws, which is reported. A sink that failed drops
 * or holds up the entries behind this one.
 */
private inline fun LogEntry.orReduced(render: () -> String): String = try {
    render()
} catch (e: Throwable) {
    reducedBy(e)
}

/** [orReduced] for a whole line, which then starts with the time in UTC, the level and the tag. */
internal inline fun LogEntry.orReducedLine(render: LogEntry.() -> String): String = try {
    render()
} catch (e: Throwable) {
    "$timestamp ${level.name} ${tag.take(TAG_COLUMN).escaped()} - ${reducedBy(e).escaped()}"
}

private fun LogEntry.reducedBy(thrown: Throwable): String {
    val reduced = "${message.takeWhole(REDUCED_CHARS)} <the rest of the entry threw ${thrown::class.simpleName}>"
    try {
        reportRenderingThrew("the entry", thrown)
    } catch (_: Throwable) {
        // The line itself says so too.
    }
    return reduced
}

/** The fields and then the error as ` key=value` pairs, ready to follow the message, each part put through [escape]. */
private fun LogEntry.details(escape: (String) -> String): String = buildString {
    fields.forEach { (val key, val value) -> append(" ${escape(key)}=${escape(fieldText(value, fieldSubject(key)))}") }
    error?.let { append(" error=${escape(fieldText(it, ERROR_SUBJECT))}") }
}

private fun LogEntry.jsonLine(): String = json.encodeToString(
    JsonLine(
        timestamp = timestamp.format(JSON_TIMESTAMP),
        tag = tag,
        level = level.name,
        message = message,
        fields = JsonObject(fields.mapValues { (val key, val value) -> value.toJsonField(key) }),
        stackTrace = throwable?.safeStackTrace(),
        error = error?.let { fieldText(it, ERROR_SUBJECT) },
    ),
)

private fun Any?.toJsonField(key: String): JsonElement = when (
    val typed = this?.let { typedFieldValue(it, fieldSubject(key)) }
) {
    null -> JsonNull
    is String -> JsonPrimitive(typed)
    is Boolean -> JsonPrimitive(typed)
    else -> JsonPrimitive(typed as Number)
}

/** How a report of a throw while rendering names the field [key]. */
@InternalKernApi
public fun fieldSubject(key: String): String = "field \"$key\""

/** How a report of a throw while rendering names the entry's [LogEntry.error]. */
@InternalKernApi
public const val ERROR_SUBJECT: String = "the entry's error"

/** How a report of a throw while rendering names the entry's [LogEntry.throwable]. */
@InternalKernApi
public const val THROWABLE_SUBJECT: String = "the entry's throwable"

/**
 * The stack trace, or a placeholder when building it throws, as a `toString()` or `message` that throws makes it; that
 * throw is reported through [reportRenderingThrew].
 */
internal fun Throwable.safeStackTrace(): String = try {
    stackTraceToString()
} catch (e: Throwable) {
    reportRenderingThrew("$THROWABLE_SUBJECT: its stack trace threw", e)
    stackTracePlaceholder(e)
}

/** The stack trace, or a placeholder when building it throws, reporting nothing. */
internal fun Throwable.stackTraceOrPlaceholder(): String = try {
    stackTraceToString()
} catch (e: Throwable) {
    stackTracePlaceholder(e)
}

private fun Throwable.stackTracePlaceholder(thrown: Throwable) =
    "${this::class.simpleName}: <stack trace threw ${thrown::class.simpleName}>"

// ISO 8601 with a fixed number of fraction digits, so stamps of one offset sort as text in time order.
private fun timestampFormat(fractionDigits: Int) = DateTimeComponents.Format {
    date(LocalDate.Formats.ISO)
    char('T')
    hour()
    char(':')
    minute()
    char(':')
    second()
    char('.')
    secondFraction(fixedLength = fractionDigits)
    offset(UtcOffset.Formats.ISO)
}

private val TEXT_TIMESTAMP = timestampFormat(fractionDigits = 3)
private val JSON_TIMESTAMP = timestampFormat(fractionDigits = 9)
