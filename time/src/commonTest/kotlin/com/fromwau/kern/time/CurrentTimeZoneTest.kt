package com.fromwau.kern.time

import com.fromwau.kern.result.getOrNull
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class CurrentTimeZoneTest {
    private val winter = Instant.parse("2026-01-15T12:00:00Z")
    private val plusOne = UtcOffset(hours = 1)

    @Test
    fun `a zone the system names comes from the bundled database`() {
        val vienna = checkNotNull(timeZoneOf("Europe/Vienna").getOrNull())

        assertEquals(CurrentZone.Known(vienna), currentZoneNamed("Europe/Vienna", plusOne, winter))
        assertEquals(CurrentZone.Known(TimeZone.UTC), currentZoneNamed("UTC", UtcOffset.ZERO, winter))
    }

    @Test
    fun `a name the database lacks is kept beside the offset of the clock`() {
        listOf("PST", "SystemV/EST5", "Foo/Bar").forEach { name ->
            assertEquals(offsetOnly(plusOne, unknownName = name), currentZoneNamed(name, plusOne, winter))
        }
    }

    @Test
    fun `a system that names no zone has the offset of its clock`() {
        listOf(null, "").forEach { name ->
            assertEquals(offsetOnly(plusOne), currentZoneNamed(name, plusOne, winter))
        }
    }

    @Test
    fun `a zone whose offset the clock does not have gives the offset of the clock`() {
        assertEquals(offsetOnly(plusOne), currentZoneNamed("Asia/Tokyo", plusOne, winter))
        assertEquals(offsetOnly(plusOne), currentZoneNamed("UTC", plusOne, winter))
    }

    @Test
    fun `an offset for a name gives the offset of the clock and no known zone`() {
        listOf("GMT+01:00", "+01:00", "+03:00", "GMT").forEach { name ->
            assertEquals(offsetOnly(plusOne), currentZoneNamed(name, plusOne, winter))
        }
    }

    @Test
    fun `a clock more than 18 hours from UTC is held to 18`() {
        assertEquals(UtcOffset(hours = 18), clockOffset(seconds = 24 * 60 * 60))
        assertEquals(UtcOffset(hours = -18), clockOffset(seconds = -24 * 60 * 60))
        assertEquals(UtcOffset(hours = 5, minutes = 30), clockOffset(seconds = 19_800))
    }
}
