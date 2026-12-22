package com.fromwau.kern.time

import kotlin.time.Instant

internal actual fun systemTimeZone(now: Instant): CurrentZone {
    val default = java.util.TimeZone.getDefault()
    val offset = clockOffset(seconds = default.getOffset(now.toEpochMilliseconds()) / MILLIS_PER_SECOND)
    return currentZoneNamed(default.id, offset) { default.hasRulesOfItsName() }
}

/** Whether this is the zone the JDK itself has under this name, and not one a program made up under it. */
private fun java.util.TimeZone.hasRulesOfItsName(): Boolean {
    val named = java.util.TimeZone.getTimeZone(id)
    // getTimeZone answers GMT for a name it lacks. A SimpleTimeZone never has the rules of another kind of zone, so
    // the JDK's own zone is the one to ask.
    return named.id == id && named.hasSameRules(this)
}

private const val MILLIS_PER_SECOND = 1000
