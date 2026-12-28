package com.fromwau.kern.logger

import kotlin.time.Clock
import kotlin.time.Instant

/** The tag on every entry the logger writes about itself. */
internal const val INTERNAL_TAG = "kern.logger"

/**
 * The time, or 1970 where the clock cannot be used: an app that overflows the stack in the first use of `kotlin.time`
 * breaks it for good on the JVM and Android, and a line with a wrong time beats none.
 */
internal fun now(): Instant = try {
    Clock.System.now()
} catch (_: Throwable) {
    requireStackRoom()
    Instant.fromEpochSeconds(0)
}

internal fun internalEntry(
    level: LogLevel,
    message: String,
    fields: Map<String, Any?> = emptyMap(),
    throwable: Throwable? = null,
) = LogEntry(now(), INTERNAL_TAG, level, message, fields, throwable)

/** Entries a sink never got, between the first and the last one's timestamp. */
internal data class Gap(val count: Long, val from: Instant, val to: Instant) {
    /** When, or that this cannot be said: as for [now], what prints a time may be broken for good. */
    fun span(): String = try {
        if (from == to) "at $from" else "between $from and $to"
    } catch (_: Throwable) {
        "at a time that cannot be printed"
    }

    fun plus(other: Gap?): Gap = if (other == null) {
        this
    } else {
        Gap(count + other.count, minOf(from, other.from), maxOf(to, other.to))
    }
}

internal fun Gap?.plus(entry: LogEntry): Gap = (this ?: Gap(0, entry.timestamp, entry.timestamp))
    .plus(Gap(1, entry.timestamp, entry.timestamp))

internal fun entries(count: Long): String = if (count == 1L) "1 entry" else "$count entries"

/** The field of a [gapEntry] that says how many entries it stands for. */
internal const val DROPPED_FIELD = "dropped"

/** The entry that stands where [gap]'s entries were dropped, written to the sink they were meant for. */
internal fun gapEntry(gap: Gap) = internalEntry(
    LogLevel.WARN,
    "dropped ${entries(gap.count)} this sink did not take, logged ${gap.span()}",
    fields = mapOf(DROPPED_FIELD to gap.count),
)

// Not in Rendering.kt, whose formats would then load on the stack of the log call that reports a throw.
/** The stack trace, or a placeholder when building it throws, reporting nothing. */
internal fun Throwable.stackTraceOrPlaceholder(): String = try {
    stackTraceToString()
} catch (e: Throwable) {
    stackTracePlaceholder(e)
}

internal fun Throwable.stackTracePlaceholder(thrown: Throwable) =
    "$className: <stack trace threw ${thrown.className}>"

/** The name of its class, for a text that names what threw: an anonymous one has none, nor have some on JS. */
internal val Throwable.className: String
    get() = this::class.simpleName ?: "an unnamed error"
