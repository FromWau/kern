package com.fromwau.kern.time

import com.fromwau.kern.result.getOrNull
import kotlinx.datetime.FixedOffsetTimeZone
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * The time zone the device or system is set to: its [zone], and whether that is a real zone or only today's offset.
 *
 * ```kotlin
 * when (val current = currentTimeZone()) {
 *     is CurrentZone.Known -> println(current.zone.id) // Europe/Vienna
 *     is CurrentZone.OffsetOnly -> println("only the offset ${current.zone.offset} is known")
 * }
 * ```
 */
public sealed interface CurrentZone {
    /**
     * The zone to convert with. In an [OffsetOnly] it is right for now, but may be an hour off for a date in another
     * season.
     */
    public val zone: TimeZone

    /** The system names its zone and the time zone database has it, so [zone] is right for past and future dates. */
    public data class Known(override val zone: TimeZone) : CurrentZone

    /**
     * Only the offset the system's clock runs at right now is known, not the zone it belongs to.
     *
     * [zone] holds that one offset and no summer time. It shows the current time as the system does, but a date in
     * another season may come out an hour off, so do not save it as the user's zone or plan future dates with it.
     *
     * @property unknownName the zone name the system gave which the time zone database lacks, such as `PST`, or null
     *   when it gave none, as with the rule `TZ=EST5`, or gave one that does not fit its own clock. The JVM and Node.js
     *   hide most bad values of `TZ`, so use it for a message and not for logic.
     */
    public data class OffsetOnly(
        override val zone: FixedOffsetTimeZone,
        val unknownName: String?,
    ) : CurrentZone
}

/**
 * The time zone the device or system is set to, with the rules [timeZoneOf] finds for its name.
 *
 * ```kotlin
 * println(Clock.System.now().toLocalDateTime(currentTimeZone().zone))
 * ```
 *
 * It always answers: when the system names no zone the database has, or one that does not fit its own clock, with the
 * offset that clock runs at now, as [CurrentZone.OffsetOnly]. On an outdated JDK the zone is still [CurrentZone.Known],
 * and `java.time` may then show another time. WASI has only the variable `TZ`, and without it the zone
 * there is `UTC`.
 *
 * The zone you hold does not follow a setting the user changes; call again to see it. A desktop JVM reads the
 * setting once, when it starts.
 */
public fun currentTimeZone(): CurrentZone = systemTimeZone(Clock.System.now())

internal expect fun systemTimeZone(now: Instant): CurrentZone

/** The current zone for a system that calls it [name] while its clock runs at [offsetNow], [now]. */
internal fun currentZoneNamed(
    name: String?,
    offsetNow: UtcOffset,
    now: Instant,
): CurrentZone = currentZoneNamed(name, offsetNow) { zone ->
    // Node may name another zone than its clock runs in: TZ=PST is America/Los_Angeles to Intl and UTC to Date.
    zone.offsetAt(now) == offsetNow
}

/** The current zone for a system that calls it [name], or only [offsetNow] unless the name [isBelieved]. */
internal fun currentZoneNamed(
    name: String?,
    offsetNow: UtcOffset,
    isBelieved: (TimeZone) -> Boolean,
): CurrentZone {
    if (name.isNullOrEmpty()) return offsetOnly(offsetNow)
    val zone = timeZoneOf(name).getOrNull() ?: return offsetOnly(offsetNow, unknownName = name)
    // An offset for a name has no summer time to know of, and GMT is also what a JDK answers when it finds no zone.
    if (zone is FixedOffsetTimeZone && zone != TimeZone.UTC) return offsetOnly(offsetNow)
    return if (isBelieved(zone)) CurrentZone.Known(zone) else offsetOnly(offsetNow)
}

internal fun offsetOnly(
    offset: UtcOffset,
    unknownName: String? = null,
): CurrentZone.OffsetOnly = CurrentZone.OffsetOnly(FixedOffsetTimeZone(offset), unknownName)

private const val MAX_OFFSET_SECONDS = 18 * 60 * 60

/** The offset of a system's clock, held to the 18 hours [UtcOffset] can: a TZ rule may say up to 24. */
internal fun clockOffset(seconds: Int): UtcOffset =
    UtcOffset(seconds = seconds.coerceIn(-MAX_OFFSET_SECONDS, MAX_OFFSET_SECONDS))
