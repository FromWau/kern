@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.time

import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.getOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class IntlZoneTest {
    @Test
    fun `an instant past the range of Date has the offset at its edge`() {
        val vienna = checkNotNull(timeZoneOf("Europe/Vienna").getOrNull())
        val edge = Instant.fromEpochMilliseconds(8_640_000_000_000_000L)
        assertEquals(vienna.offsetAt(edge), vienna.offsetAt(Instant.fromEpochSeconds(Long.MAX_VALUE)))
        val start = Instant.fromEpochMilliseconds(-8_640_000_000_000_000L)
        assertEquals(vienna.offsetAt(start), vienna.offsetAt(Instant.fromEpochSeconds(Long.MIN_VALUE)))
    }

    @Test
    fun `a link in another casing resolved to a zone of another name is found`() {
        assertEquals("us/pacific", timeZoneOf("us/pacific").getOrNull()?.id)
    }

    @Test
    fun `a runtime that writes an offset in another shape is unsupported`() {
        assertEquals(Err(TimeZoneError.Unsupported(NativeUnavailable.NoIntlOffsets)), zoneWhileFormatting("CET"))
    }

    @Test
    fun `a runtime that writes no time zone name part is unsupported`() {
        assertEquals(Err(TimeZoneError.Unsupported(NativeUnavailable.NoIntlOffsets)), zoneWhileFormatting(null))
    }

    // The first lookup settles whether Intl answers at all, so it runs before the formatting is replaced.
    private fun zoneWhileFormatting(timeZoneName: String?): Any {
        assertEquals("Europe/Vienna", timeZoneOf("Europe/Vienna").getOrNull()?.id)
        replaceFormatToParts(timeZoneName)
        try {
            return timeZoneOf("Europe/Vienna")
        } finally {
            restoreFormatToParts()
        }
    }
}

private fun replaceFormatToParts(timeZoneName: String?): Unit = js(
    "{ const original = Intl.DateTimeFormat.prototype.formatToParts; " +
        "globalThis.kernOriginalFormatToParts = original; " +
        "Intl.DateTimeFormat.prototype.formatToParts = function (date) { " +
        "return timeZoneName === null ? [] : [{ type: 'timeZoneName', value: timeZoneName }] } }",
)

private fun restoreFormatToParts(): Unit = js(
    "{ Intl.DateTimeFormat.prototype.formatToParts = globalThis.kernOriginalFormatToParts }",
)
