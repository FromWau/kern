@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.time

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js
import kotlin.time.Instant

internal actual fun systemTimeZone(now: Instant): CurrentZone {
    val behindUtcSeconds = minutesBehindUtc(now.toEpochMilliseconds().toDouble()) * SECONDS_PER_MINUTE
    val offset = clockOffset(seconds = -behindUtcSeconds.toInt())
    val current = currentZoneNamed(intlZoneName(), offset)
    // Node may name another zone than its clock runs in: TZ=PST is America/Los_Angeles to Intl and UTC to Date.
    return if (current is CurrentZone.Known && current.zone.offsetAt(now) != offset) offsetOnly(offset) else current
}

private const val SECONDS_PER_MINUTE = 60

private fun minutesBehindUtc(epochMillis: Double): Double = js("new Date(epochMillis).getTimezoneOffset()")

// Not kotlinx-datetime's currentTimeZoneId(): Node leaves the name undefined under TZ=EST5, which it returns as a
// String, and on wasmJs the first use of that String is a trap no catch can hold. Etc/Unknown is ICU's name for none.
private fun intlZoneName(): String? = js(
    """(function () {
        if (typeof Intl === 'undefined') return null;
        var name = Intl.DateTimeFormat().resolvedOptions().timeZone;
        return !name || name === 'Etc/Unknown' ? null : name;
    })()""",
)
