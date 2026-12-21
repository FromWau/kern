package com.fromwau.kern.time

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.flatMap
import com.fromwau.kern.result.map
import com.fromwau.kern.result.mapResult
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.toInstant
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** `Date`'s range, 8.64e15 ms either side of 1970, to which the lookups of [OffsetLookupRules] clamp an instant. */
private const val DATE_LIMIT_MILLIS = 8_640_000_000_000_000L

/** Where a lookup is tried when its zone is found: `Date`'s edges and 1970. */
internal val probedMillis: List<Long> = listOf(-DATE_LIMIT_MILLIS, 0L, DATE_LIMIT_MILLIS)

/** This instant in milliseconds since 1970, clamped to `Date`'s range. */
internal fun Instant.toDateMillis(): Long = toEpochMilliseconds().coerceIn(-DATE_LIMIT_MILLIS, DATE_LIMIT_MILLIS)

/** How a [Zone] answers. */
internal interface ZoneRules {
    fun offsetAt(instant: Instant): Result<UtcOffset, ZoneLookupError>

    fun instantOf(dateTime: LocalDateTime): Result<Instant, ZoneLookupError>
}

// A day inside the years LocalDateTime holds, so that any offset up to 18 hours still lands within them.
private val earliest = LocalDateTime(-999_999_999, 1, 2, 0, 0).toInstant(UtcOffset.ZERO)
private val latest = LocalDateTime(999_999_999, 12, 30, 0, 0).toInstant(UtcOffset.ZERO)

/** A kotlinx-datetime zone's own answers. */
internal class KotlinxRules(private val zone: TimeZone) : ZoneRules {
    override fun offsetAt(instant: Instant): Result<UtcOffset, ZoneLookupError> =
        Ok(zone.offsetAt(instant.coerceIn(earliest, latest)))

    override fun instantOf(dateTime: LocalDateTime): Result<Instant, ZoneLookupError> =
        Ok(dateTime.toInstant(zone, TransitionHandler.USE_OFFSET_BEFORE))
}

/**
 * Answers from [lookup] alone, which knows no transitions: a date and time takes kotlinx-datetime's choice among the
 * offsets a day before and a day after it, so a zone must not change its offset twice within two days.
 */
internal class OffsetLookupRules(private val lookup: (Instant) -> Result<UtcOffset, ZoneLookupError>) : ZoneRules {
    override fun offsetAt(instant: Instant): Result<UtcOffset, ZoneLookupError> = lookup(instant)

    override fun instantOf(dateTime: LocalDateTime): Result<Instant, ZoneLookupError> {
        val asUtc = dateTime.toInstant(UtcOffset.ZERO)
        return offsetAt(asUtc - 1.days).flatMap { before ->
            offsetAt(asUtc + 1.days).flatMap { after -> instantOf(dateTime, before, after) }
        }
    }

    private fun instantOf(
        dateTime: LocalDateTime,
        before: UtcOffset,
        after: UtcOffset,
    ): Result<Instant, ZoneLookupError> = listOf(before, after)
        .distinct()
        .map { offset -> dateTime.toInstant(offset) to offset }
        .mapResult { (instant, offset) -> offsetAt(instant).map { at -> instant.takeIf { at == offset } } }
        // None shows it in a gap, where kotlinx-datetime takes the offset before the gap.
        .map { shown -> shown.filterNotNull().minOrNull() ?: dateTime.toInstant(before) }
}
