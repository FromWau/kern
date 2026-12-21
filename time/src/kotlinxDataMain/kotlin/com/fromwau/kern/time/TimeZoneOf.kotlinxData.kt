package com.fromwau.kern.time

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext

internal actual fun regionZoneOf(
    name: String,
    kotlinx: TimeZone?,
): Result<Zone, TimeZoneError> {
    if (kotlinx == null) return Err(TimeZoneError.Unknown(name))
    // A case-insensitive file system, as macOS has by default, would find europe/vienna as a file.
    if (name !in kotlinxZoneIds) return Err(TimeZoneError.Unknown(name))
    return Ok(Zone(kotlinx.id, KotlinxRules(kotlinx)))
}

private val kotlinxZoneIds: Set<String> by lazy { TimeZoneContext.System.availableZoneIds() }
