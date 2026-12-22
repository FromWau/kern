package com.fromwau.kern.time

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.zoneinfo.Bundled

/**
 * Finds the time zone [name] names: a zone of the IANA time zone database by its name (`Europe/Vienna`), `UTC`, or an
 * offset (`+02:00`).
 *
 * ```kotlin
 * val vienna = timeZoneOf("Europe/Vienna").getOrNull() ?: return
 * println(Instant.parse("2026-07-01T12:00:00Z").toLocalDateTime(vienna)) // 2026-07-01T14:00
 * ```
 *
 * The zones are those of the IANA database that kotlinx-datetime-zoneinfo bundles, the same table on every target,
 * whatever database the system holds. `TimeZoneContext.Bundled.availableZoneIds()` lists them. Declare a newer
 * `org.jetbrains.kotlinx:kotlinx-datetime-zoneinfo`, built for the kotlinx-datetime your build resolves, to get a
 * newer IANA release; Gradle takes the higher version. Each call reads the zone from the table again, so look a zone
 * up once and keep it.
 *
 * A name is matched in its IANA casing, so `europe/vienna` is unknown. A link such as `US/Pacific` keeps its own name
 * as the zone's [TimeZone.id].
 *
 * @return the zone, or [TimeZoneError.Unknown] for a name the database lacks or an offset past 18 hours.
 */
public fun timeZoneOf(name: String): Result<TimeZone, TimeZoneError.Unknown> {
    val zone = TimeZoneContext.Bundled.getOrNull(name) ?: return Err(TimeZoneError.Unknown(name))
    return Ok(zone)
}

/** Why [timeZoneOf] or [currentTimeZone] found no zone. */
public sealed interface TimeZoneError : ResultError {
    /** The time zone database has no zone [name] in that casing, or [name] is an offset past 18 hours. */
    public data class Unknown(val name: String) : TimeZoneError

    /**
     * The system does not name the zone it is set to, as on a Linux host whose `/etc/localtime` is a file of no known
     * zone. Only [currentTimeZone] answers this.
     */
    public data object CurrentUnnamed : TimeZoneError
}
