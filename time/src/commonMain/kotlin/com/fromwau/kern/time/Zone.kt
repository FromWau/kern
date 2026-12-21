package com.fromwau.kern.time

import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.result.flatMap
import kotlinx.datetime.DateTimeArithmeticException
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** A time zone [timeZoneOf] found by name. Two zones are equal when their [id]s are. */
public class Zone internal constructor(
    /** The name the zone was asked for, or an offset's own form, such as `+02:00` for `+2`. */
    public val id: String,
    internal val rules: ZoneRules,
) {
    /**
     * The offset from UTC this zone has at [instant]. An instant past the range a target holds has the offset at that
     * range's edge: on the JVM, Android and native targets but Windows, the years `LocalDateTime` holds (about 1e9
     * either side of 1970), and on JS, wasmJs and Windows, `Date`'s range, more than 8.64e15 ms from 1970.
     *
     * @return the offset, or [ZoneLookupError.Unsupported] where the host's database answered when the zone was found
     *   and no longer does at this instant, which only JS, wasmJs and Windows can meet.
     */
    public fun offsetAt(instant: Instant): Result<UtcOffset, ZoneLookupError> = rules.offsetAt(instant)

    override fun equals(other: Any?): Boolean = other is Zone && other.id == id

    override fun hashCode(): Int = id.hashCode()

    override fun toString(): String = id
}

/** Why a [Zone] could not answer for an instant or a date and time. */
public sealed interface ZoneLookupError : ResultError {
    /** The zone's host database found the zone, then gave no offset at this instant, for the reason [why] gives. */
    public data class Unsupported(val why: NativeUnavailable) : ZoneLookupError

    /** The date and time is past the years `LocalDateTime` holds, which is within a year of [Instant]'s own limits. */
    public data object OutOfRange : ZoneLookupError
}

/**
 * The date and time a clock in [zone] shows at this instant.
 *
 * @return the date and time, [ZoneLookupError.OutOfRange] for an instant within a year of [Instant]'s own limits, past
 *   the years `LocalDateTime` holds, or [ZoneLookupError.Unsupported] as [Zone.offsetAt] answers it.
 */
public fun Instant.toLocalDateTime(zone: Zone): Result<LocalDateTime, ZoneLookupError> =
    zone.offsetAt(this).flatMap { offset ->
        try {
            Ok(toLocalDateTime(offset.asTimeZone()))
        } catch (_: DateTimeArithmeticException) {
            Err(ZoneLookupError.OutOfRange)
        }
    }

/**
 * The instant a clock in [zone] shows this date and time, as kotlinx-datetime's `toInstant` answers it with
 * `TransitionHandler.USE_OFFSET_BEFORE`: in a gap, such as the hour skipped when summer time starts, the offset before
 * the gap; in an overlap, the earlier instant.
 *
 * @return the instant, or [ZoneLookupError.Unsupported] as [Zone.offsetAt] answers it.
 */
public fun LocalDateTime.toInstant(zone: Zone): Result<Instant, ZoneLookupError> = zone.rules.instantOf(this)
