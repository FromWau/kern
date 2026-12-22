package com.fromwau.kern.time

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.getOrNull
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.UtcOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class FixedZoneTest {
    private val now = Instant.parse("2026-07-01T12:00:00Z")

    @Test
    fun `UTC and an offset name answer their offset`() {
        val utc = checkNotNull(timeZoneOf("UTC").getOrNull())
        assertEquals("UTC", utc.id)
        assertEquals(UtcOffset.ZERO, utc.offsetAt(now))
        val plusTwo = checkNotNull(timeZoneOf("+02:00").getOrNull())
        assertEquals("+02:00", plusTwo.id)
        assertEquals(UtcOffset(hours = 2), plusTwo.offsetAt(now))
        assertEquals(Ok(LocalDateTime.parse("2026-07-01T14:00")), now.toLocalDateTime(plusTwo))
        assertEquals(now, LocalDateTime.parse("2026-07-01T14:00").toInstant(plusTwo))
    }

    @Test
    fun `an offset reads in its short forms and after UTC`() {
        listOf("+2", "+0200", "UTC+2").forEach { name ->
            assertEquals(UtcOffset(hours = 2), timeZoneOf(name).getOrNull()?.offsetAt(now), name)
        }
    }

    @Test
    fun `an offset after a prefix keeps the prefix in its id`() {
        val ids = listOf("GMT+1", "UTC+2", "UT", "GMT+0", "-00:00").map { name -> timeZoneOf(name).getOrNull()?.id }

        assertEquals(listOf("GMT+01:00", "UTC+02:00", "UT", "GMT", "Z"), ids)
    }

    @Test
    fun `an offset past 18 hours is unknown`() {
        assertEquals(Err(TimeZoneError.Unknown("+25:00")), timeZoneOf("+25:00"))
    }

    @Test
    fun `SYSTEM is unknown`() {
        assertEquals(Err(TimeZoneError.Unknown("SYSTEM")), timeZoneOf("SYSTEM"))
    }

    @Test
    fun `an instant past the last local date and time is out of range`() {
        val utc = checkNotNull(timeZoneOf("UTC").getOrNull())
        // fromEpochSeconds clamps to the last instant, in the year 1,000,000,000, past LocalDateTime's 999,999,999.
        assertEquals(Err(ZoneLookupError.OutOfRange), Instant.fromEpochSeconds(Long.MAX_VALUE).toLocalDateTime(utc))
    }

    @Test
    fun `zones of one name are equal`() {
        assertEquals(timeZoneOf("+02:00"), timeZoneOf("+02:00"))
    }
}
