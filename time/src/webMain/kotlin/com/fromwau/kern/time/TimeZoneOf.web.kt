@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.time

import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlin.time.Instant

// Without @js-joda/timezone kotlinx-datetime has no region zones here, so Intl answers them from the host's ICU.
internal actual fun regionZoneOf(
    name: String,
    kotlinx: TimeZone?,
): Result<Zone, TimeZoneError> {
    if (!intlAnswersOffsets) return Err(TimeZoneError.Unsupported(NativeUnavailable.NoIntlOffsets))
    val formatter = offsetFormatterOrNull(name) ?: return Err(TimeZoneError.Unknown(name))
    // A zone whose offsets Intl writes in another shape would make a lookup fail later, so it is refused here.
    if (!writesOffsets(formatter)) return Err(TimeZoneError.Unsupported(NativeUnavailable.NoIntlOffsets))
    val resolved = resolvedZone(formatter)
    // Intl matches names in any casing, and the JVM and native in IANA's only.
    if (resolved != name && resolved.equals(name, ignoreCase = true)) return Err(TimeZoneError.Unknown(name))
    return Ok(Zone(name, OffsetLookupRules { instant -> offsetAt(formatter, instant) }))
}

private val intlAnswersOffsets: Boolean by lazy {
    offsetFormatterOrNull("UTC")?.let(::writesOffsets) == true
}

/** Whether [formatter] writes an offset ECMA-402's way at 1970 and at both edges of `Date`'s range. */
private fun writesOffsets(formatter: JsAny): Boolean = probedMillis.all { millis ->
    offsetOrNull(formatter, millis) != null
}

private fun offsetAt(
    formatter: JsAny,
    instant: Instant,
): Result<UtcOffset, ZoneLookupError> {
    // writesOffsets checked the edges and 1970 only, so an offset written elsewhere is a deviation of that zone alone.
    val offset = offsetOrNull(formatter, instant.toDateMillis())
    return offset?.let(::Ok) ?: Err(ZoneLookupError.Unsupported(NativeUnavailable.NoIntlOffsets))
}

private fun offsetOrNull(
    formatter: JsAny,
    millis: Long,
): UtcOffset? {
    val text = offsetText(formatter, millis.toDouble()) ?: return null
    // ECMA-402 writes longOffset as GMT alone for zero, else GMT and ±HH:mm, with :ss where the seconds are not zero.
    val offset = if (text == "GMT") "+00:00" else text.removePrefix("GMT")
    return UtcOffset.Formats.ISO.parseOrNull(offset)
}

/** One formatter per zone, kept by its [Zone]: building one costs about 16 times a lookup. */
private fun offsetFormatterOrNull(name: String): JsAny? = js(
    "(() => { try { return typeof Intl === 'object' ? " +
        "new Intl.DateTimeFormat('en-US', { timeZone: name, timeZoneName: 'longOffset' }) : null " +
        "} catch (e) { return null } })()",
)

private fun resolvedZone(formatter: JsAny): String = js("formatter.resolvedOptions().timeZone")

private fun offsetText(
    formatter: JsAny,
    millis: Double,
): String? = js(
    "(() => { const part = formatter.formatToParts(new Date(millis)).find(p => p.type === 'timeZoneName'); " +
        "return part === undefined ? null : part.value })()",
)
