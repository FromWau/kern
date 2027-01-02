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
}

internal fun entries(count: Long): String = if (count == 1L) "1 entry" else "$count entries"

/** The field of a [gapEntry] that says how many entries it stands for. */
internal const val DROPPED_FIELD = "dropped"

/** The field of a [gapEntry] that is true where there may be more of them than it says. */
internal const val NO_ROOM_FIELD = "no_room"

/** Why a sink may have lost more entries than the logger can count, for the end of a text. */
internal const val WAS_FULL = "the stack or the memory was full"

/**
 * What a warning tells a sink of the entries it never got.
 *
 * @param counted those counted since the last one; null for none.
 * @param hadNoRoom whether log calls that had no room may have lost it more.
 * @param isCountBroken whether the number in [counted] may be wrong, and is not to be told.
 */
internal data class Untold(val counted: Gap?, val hadNoRoom: Boolean = false, val isCountBroken: Boolean = false)

/** The entry that stands where the entries of [untold] were dropped, written to the sink they were meant for. */
internal fun gapEntry(untold: Untold): LogEntry {
    val gap = untold.counted
    val dropped = if (gap == null) "" else "dropped ${entries(gap.count)} this sink did not take, logged ${gap.span()}"
    val message = when {
        untold.isCountBroken ->
            "dropped entries this sink did not take, and cannot say how many, as $WAS_FULL"
        gap == null -> "may have lost entries, as $WAS_FULL"
        untold.hadNoRoom -> "$dropped, and may have lost more, as $WAS_FULL"
        else -> dropped
    }
    // Without buildMap, whose class makes an object as it loads: a full heap with no room for that breaks it for good.
    val fields = when {
        gap == null || untold.isCountBroken -> mapOf(NO_ROOM_FIELD to true)
        untold.hadNoRoom -> mapOf(DROPPED_FIELD to gap.count, NO_ROOM_FIELD to true)
        else -> mapOf(DROPPED_FIELD to gap.count)
    }
    return internalEntry(LogLevel.WARN, message, fields)
}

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
