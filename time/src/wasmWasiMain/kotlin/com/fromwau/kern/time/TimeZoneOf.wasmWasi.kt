package com.fromwau.kern.time

import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result
import kotlinx.datetime.TimeZone

// kotlinx-datetime reads every offset name itself, so one it refused is malformed rather than out of reach.
internal actual fun regionZoneOf(
    name: String,
    kotlinx: TimeZone?,
): Result<Zone, TimeZoneError> = Err(
    if (name.isEmpty() || looksLikeOffset(name)) {
        TimeZoneError.Unknown(name)
    } else {
        TimeZoneError.Unsupported(NativeUnavailable.WasiWithoutTimeZones)
    },
)

private val offsetPrefixes = listOf("UTC", "GMT", "UT", "")

private fun looksLikeOffset(name: String): Boolean = offsetPrefixes
    .map { prefix -> name.removePrefix(prefix) }
    .any { rest -> rest.startsWith('+') || rest.startsWith('-') }
