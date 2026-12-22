@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.time

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKStringFromUtf16
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.UtcOffset
import platform.windows.DYNAMIC_TIME_ZONE_INFORMATION
import platform.windows.GetDynamicTimeZoneInformation
import platform.windows.TIME_ZONE_ID_DAYLIGHT
import platform.windows.TIME_ZONE_ID_INVALID
import platform.windows.TIME_ZONE_ID_STANDARD
import kotlin.time.Clock
import kotlin.time.Instant

// Windows tells its offset only for the moment it is asked, so the time is taken with it and not before.
internal actual fun systemTimeZone(now: Instant): CurrentZone = knownOnSecondReading {
    readWindowsSetting()?.timeZone(ianaName = ianaNameOrNull(), now = Clock.System.now()) ?: offsetOnly(UtcOffset.ZERO)
}

/** What [read] answers, asked once more if that is no known zone: the clocks may change between its two readings. */
internal fun knownOnSecondReading(read: () -> CurrentZone): CurrentZone {
    val first = read()
    return if (first is CurrentZone.Known) first else read()
}

/** Windows' own zone setting: its key's name, the clock's offset now, and whether the user switched off summer time. */
internal class WindowsSetting(
    val keyName: String,
    val offsetNow: UtcOffset,
    val summerTimeOff: Boolean,
)

internal fun WindowsSetting.timeZone(
    ianaName: String?,
    now: Instant,
): CurrentZone {
    if (ianaName == null) return offsetOnly(offsetNow, unknownName = keyName.ifEmpty { null })
    val current = currentZoneNamed(ianaName, offsetNow, now)
    val changesClocks = current.zone.transitionsAfter(now).any()
    return if (summerTimeOff && changesClocks) offsetOnly(offsetNow) else current
}

private fun readWindowsSetting(): WindowsSetting? = memScoped {
    val info = alloc<DYNAMIC_TIME_ZONE_INFORMATION>()
    val seasonBias = when (GetDynamicTimeZoneInformation(info.ptr)) {
        TIME_ZONE_ID_INVALID -> return null
        TIME_ZONE_ID_DAYLIGHT.toUInt() -> info.DaylightBias
        TIME_ZONE_ID_STANDARD.toUInt() -> info.StandardBias
        else -> 0
    }
    WindowsSetting(
        keyName = info.TimeZoneKeyName.toKStringFromUtf16(),
        offsetNow = clockOffset(seconds = -(info.Bias + seasonBias) * SECONDS_PER_MINUTE),
        summerTimeOff = info.DynamicDaylightTimeDisabled.toInt() != 0,
    )
}

private const val SECONDS_PER_MINUTE = 60

private fun ianaNameOrNull(): String? = try {
    TimeZoneContext.System.currentTimeZoneId()
} catch (_: IllegalStateException) {
    // kotlinx-datetime knows no IANA name for the key.
    null
}
