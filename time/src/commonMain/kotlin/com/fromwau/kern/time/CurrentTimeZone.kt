package com.fromwau.kern.time

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result
import kotlinx.datetime.IllegalTimeZoneException
import kotlinx.datetime.TimeZone

/**
 * The time zone the device or system is set to, with the rules [timeZoneOf] finds for its name.
 *
 * ```kotlin
 * val zone = currentTimeZone().getOrElse { TimeZone.UTC }
 * println(Clock.System.now().toLocalDateTime(zone))
 * ```
 *
 * The JVM answers with `java.util.TimeZone.getDefault()`. WASI has no such setting, so the zone there is always `UTC`.
 * The zone you hold does not follow a setting the user changes; call again to see it.
 *
 * @return the zone, [TimeZoneError.Unknown] when the bundled database lacks the zone the system names, or
 *   [TimeZoneError.CurrentUnnamed] when the system names none.
 */
public fun currentTimeZone(): Result<TimeZone, TimeZoneError> = currentTimeZone(::currentZoneName)

/** [currentTimeZone] with the name [readName] gives; null or a throw of [currentZoneName] means the system names none. */
internal fun currentTimeZone(readName: () -> String?): Result<TimeZone, TimeZoneError> {
    val name = try {
        readName()
    } catch (_: IllegalTimeZoneException) {
        // Linux, where /etc/localtime is a file of no known zone.
        null
    } catch (_: IllegalStateException) {
        // Windows, where the setting cannot be read or has no IANA name.
        null
    }
    return if (name == null) Err(TimeZoneError.CurrentUnnamed) else timeZoneOf(name)
}

/**
 * The name the system gives its current zone. When it gives none, null, [IllegalTimeZoneException] or
 * [IllegalStateException], as kotlinx-datetime throws them.
 */
internal expect fun currentZoneName(): String?
