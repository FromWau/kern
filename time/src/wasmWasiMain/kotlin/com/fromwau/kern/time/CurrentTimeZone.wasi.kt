package com.fromwau.kern.time

import com.fromwau.kern.env.SystemVariables
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlin.time.Instant

internal actual fun systemTimeZone(now: Instant): CurrentZone = wasiTimeZone(SystemVariables.getOs("TZ")?.toString(), now)

internal fun wasiTimeZone(
    tz: String?,
    now: Instant,
): CurrentZone = tz?.let { WasiZoneSettings(it).zoneOfVariable(it, now) } ?: CurrentZone.Known(TimeZone.UTC)

/** A WASI host hands over variables, but no zone files and no clock other than UTC's. */
private class WasiZoneSettings(override val tz: String) : PosixZoneSettings {
    override val tzdir: String? get() = null

    override fun linkTarget(path: String): String? = null

    override fun exists(path: String): Boolean = false

    override fun text(path: String): String? = null

    override fun offsetAt(instant: Instant): UtcOffset = UtcOffset.ZERO
}
