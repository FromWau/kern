package com.fromwau.kern.time

import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.UtcOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class ZoneFailureTest {
    private val failure = Err(ZoneLookupError.Unsupported(NativeUnavailable.NoIntlOffsets))
    private val broken = Instant.parse("2026-07-01T00:00:00Z")
    private val zone = Zone(
        "Test/Zone",
        OffsetLookupRules { instant -> if (instant == broken) failure else Ok(UtcOffset(hours = 2)) },
    )

    @Test
    fun `an offset lookup that fails is a typed error at that instant only`() {
        assertEquals(failure, zone.offsetAt(broken))
        assertEquals(Ok(UtcOffset(hours = 2)), zone.offsetAt(broken + 1.minutes))
    }

    @Test
    fun `a local time whose instant needs a failed lookup is a typed error`() {
        assertEquals(failure, LocalDateTime.parse("2026-07-01T02:00").toInstant(zone))
        assertEquals(failure, broken.toLocalDateTime(zone))
        assertEquals(Ok(Instant.parse("2026-07-10T00:00:00Z")), LocalDateTime.parse("2026-07-10T02:00").toInstant(zone))
    }
}
