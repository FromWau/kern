package com.fromwau.kern.time

import kotlinx.datetime.TimeZoneContext
import kotlin.time.Instant

// TZ is read here, as Foundation drops one it knows no zone for, such as EST5, and names the device's zone instead.
internal actual fun systemTimeZone(now: Instant): CurrentZone = with(SystemZoneSettings) {
    tz?.let { zoneOfVariable(it, now) }
        ?: currentZoneNamed(TimeZoneContext.System.currentTimeZoneId(), offsetAt(now), now)
}
