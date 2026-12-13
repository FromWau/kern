@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.time

import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.time.icu.kern_icu_available
import com.fromwau.kern.time.icu.kern_icu_hasZone
import com.fromwau.kern.time.icu.kern_icu_offsetMillis
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.cinterop.wcstr
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlin.time.Instant

// kotlinx-datetime reads Windows' registry here, which has no history before 1970 and no IANA links, so the system's
// ICU answers as it does for Node's Intl.
internal actual fun regionZoneOf(
    name: String,
    kotlinx: TimeZone?,
): Result<Zone, TimeZoneError> {
    if (kern_icu_available() == 0) return Err(TimeZoneError.Unsupported(NativeUnavailable.NoWindowsIcu))
    if (memScoped { kern_icu_hasZone(name.wcstr.getPointer(this), name.length) } == 0) {
        return Err(TimeZoneError.Unknown(name))
    }
    if (probedMillis.any { millis -> offsetOrNull(name, millis) == null }) {
        return Err(TimeZoneError.Unsupported(NativeUnavailable.NoWindowsIcu))
    }
    return Ok(Zone(name, OffsetLookupRules { instant -> offsetAt(name, instant) }))
}

private fun offsetAt(
    name: String,
    instant: Instant,
): Result<UtcOffset, ZoneLookupError> {
    // The zone answered at both edges and 1970 when it was found, so only a failure of ICU itself gets here.
    val offset = offsetOrNull(name, instant.toDateMillis())
    return offset?.let(::Ok) ?: Err(ZoneLookupError.Unsupported(NativeUnavailable.NoWindowsIcu))
}

private fun offsetOrNull(
    name: String,
    millis: Long,
): UtcOffset? = memScoped {
    val offset = alloc<IntVar>()
    val found = kern_icu_offsetMillis(name.wcstr.getPointer(this), name.length, millis.toDouble(), offset.ptr)
    val seconds = offset.value / MILLIS_PER_SECOND
    // UtcOffset throws past 18 hours, which only a broken ICU answers.
    if (found == 0 || seconds !in offsetSecondsRange) null else UtcOffset(seconds = seconds)
}

private const val MILLIS_PER_SECOND = 1000

private val offsetSecondsRange = -18 * 3600..18 * 3600
