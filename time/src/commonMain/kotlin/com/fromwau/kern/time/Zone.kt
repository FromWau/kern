package com.fromwau.kern.time

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import kotlinx.datetime.DateTimeArithmeticException
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** A time zone [timeZoneOf] found by name. Two zones are equal when their [id]s are. */
public class Zone internal constructor(private val rules: TimeZone) {
    /** The name the zone was asked for, or an offset's own form, such as `+02:00` for `+2`. */
    public val id: String = rules.id

    /**
     * The offset from UTC this zone has at [instant]. An instant past the years `LocalDateTime` holds, about 1e9
     * either side of 1970, has the offset at that range's edge.
     */
    public fun offsetAt(instant: Instant): UtcOffset = rules.offsetAt(instant.coerceIn(earliest, latest))

    internal fun instantOf(dateTime: LocalDateTime): Instant =
        dateTime.toInstant(rules, TransitionHandler.USE_OFFSET_BEFORE)

    override fun equals(other: Any?): Boolean = other is Zone && other.id == id

    override fun hashCode(): Int = id.hashCode()

    override fun toString(): String = id
}

// A day inside the years LocalDateTime holds, so that any offset up to 18 hours still lands within them.
private val earliest = LocalDateTime(-999_999_999, 1, 2, 0, 0).toInstant(UtcOffset.ZERO)
private val latest = LocalDateTime(999_999_999, 12, 30, 0, 0).toInstant(UtcOffset.ZERO)

/** Why a [Zone] could not answer for an instant. */
public sealed interface ZoneLookupError : ResultError {
    /** The date and time is past the years `LocalDateTime` holds, which is within a year of [Instant]'s own limits. */
    public data object OutOfRange : ZoneLookupError
}

/**
 * The date and time a clock in [zone] shows at this instant.
 *
 * @return the date and time, or [ZoneLookupError.OutOfRange] for an instant within a year of [Instant]'s own limits,
 *   past the years `LocalDateTime` holds.
 */
public fun Instant.toLocalDateTime(zone: Zone): Result<LocalDateTime, ZoneLookupError> = try {
    Ok(toLocalDateTime(zone.offsetAt(this).asTimeZone()))
} catch (_: DateTimeArithmeticException) {
    Err(ZoneLookupError.OutOfRange)
}

/**
 * The instant a clock in [zone] shows this date and time, as kotlinx-datetime's `toInstant` answers it with
 * `TransitionHandler.USE_OFFSET_BEFORE`: in a gap, such as the hour skipped when summer time starts, the offset before
 * the gap; in an overlap, the earlier instant.
 */
public fun LocalDateTime.toInstant(zone: Zone): Instant = zone.instantOf(this)
