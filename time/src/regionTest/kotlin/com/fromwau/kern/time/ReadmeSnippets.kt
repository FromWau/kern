package com.fromwau.kern.time

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.getOrNull
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.UtcOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

// The README's quick start, run so its answers keep matching.
class ReadmeSnippets {
    @Test
    fun `the quick start finds Vienna and answers its offset local time and a gap`() {
        val vienna = checkNotNull(timeZoneOf("Europe/Vienna").getOrNull())
        val noon = Instant.parse("2026-07-01T12:00:00Z")
        assertEquals(Ok(UtcOffset(hours = 2)), vienna.offsetAt(noon))
        assertEquals("+02:00", vienna.offsetAt(noon).getOrNull().toString())
        assertEquals("2026-07-01T14:00", noon.toLocalDateTime(vienna).getOrNull().toString())
        val gap = LocalDateTime.parse("2026-03-29T02:30").toInstant(vienna)
        assertEquals("2026-03-29T01:30:00Z", gap.getOrNull().toString())
        assertEquals(Err(TimeZoneError.Unknown("europe/vienna")), timeZoneOf("europe/vienna"))
        assertEquals("Error(error=Unknown(name=europe/vienna))", timeZoneOf("europe/vienna").toString())
    }
}
