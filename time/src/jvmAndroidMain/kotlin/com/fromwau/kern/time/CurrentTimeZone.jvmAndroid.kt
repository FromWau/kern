package com.fromwau.kern.time

import kotlin.time.Instant

internal actual fun systemTimeZone(now: Instant): CurrentZone {
    val default = java.util.TimeZone.getDefault()
    val offset = clockOffset(seconds = default.getOffset(now.toEpochMilliseconds()) / MILLIS_PER_SECOND)
    return currentZoneNamed(default.id, offset, now)
}

private const val MILLIS_PER_SECOND = 1000
