package com.fromwau.kern.time

import kotlin.time.Instant

internal actual fun systemTimeZone(now: Instant): CurrentZone = SystemZoneSettings.linuxTimeZone(now)

// Not kotlinx-datetime's currentTimeZoneId(), which never reads TZ and takes a link to a missing file for UTC.
internal fun PosixZoneSettings.linuxTimeZone(now: Instant): CurrentZone =
    tz?.let { zoneOfVariable(it, now) } ?: zoneOfFile(LOCALTIME, now)
