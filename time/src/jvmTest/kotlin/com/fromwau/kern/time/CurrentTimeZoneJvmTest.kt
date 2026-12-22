package com.fromwau.kern.time

import com.fromwau.kern.result.getOrNull
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import java.util.SimpleTimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.time.Clock
import kotlin.time.Instant

class CurrentTimeZoneJvmTest {
    private fun currentUnder(
        default: java.util.TimeZone,
        now: Instant = Clock.System.now(),
    ): CurrentZone {
        val previous = java.util.TimeZone.getDefault()
        java.util.TimeZone.setDefault(default)
        return try {
            systemTimeZone(now)
        } finally {
            java.util.TimeZone.setDefault(previous)
        }
    }

    private fun currentUnder(id: String): CurrentZone = currentUnder(java.util.TimeZone.getTimeZone(id))

    @Test
    fun `the default zone of the JVM is known by its name`() {
        assertEquals(CurrentZone.Known(checkNotNull(timeZoneOf("Asia/Tokyo").getOrNull())), currentUnder("Asia/Tokyo"))
        assertEquals(CurrentZone.Known(TimeZone.UTC), currentUnder("UTC"))
    }

    @Test
    fun `a default zone only the JDK names gives its offset and name`() {
        assertEquals(offsetOnly(UtcOffset(hours = -5), unknownName = "SystemV/EST5"), currentUnder("SystemV/EST5"))
    }

    @Test
    fun `a default zone that is an offset or the fallback of the JDK is no known zone`() {
        assertEquals(offsetOnly(UtcOffset(hours = 1)), currentUnder("GMT+01:00"))
        assertEquals(offsetOnly(UtcOffset.ZERO), currentUnder("Foo/Bar"))
    }

    @Test
    fun `a default zone of the program with an offset past 18 hours does not throw`() {
        val farAhead = SimpleTimeZone(24 * 60 * 60 * 1000, "Mine")

        assertEquals(offsetOnly(UtcOffset(hours = 18), unknownName = "Mine"), currentUnder(farAhead))
    }

    @Test
    fun `a default zone that runs at another offset than its name says gives its offset`() {
        val anHourAhead = SimpleTimeZone(60 * 60 * 1000, "UTC")

        assertEquals(offsetOnly(UtcOffset(hours = 1)), currentUnder(anHourAhead))
    }

    @Test
    fun `a default zone is known by its name when the table of the JDK gives it another offset`() {
        // Every JDK differs from the bundled table here: java.util.TimeZone knows no local mean time.
        val before1893 = Instant.parse("1890-01-01T12:00:00Z")
        val vienna = checkNotNull(timeZoneOf("Europe/Vienna").getOrNull())
        val default = java.util.TimeZone.getTimeZone("Europe/Vienna")
        assertNotEquals(
            vienna.offsetAt(before1893).totalSeconds * 1000,
            default.getOffset(before1893.toEpochMilliseconds()),
        )

        assertEquals(CurrentZone.Known(vienna), currentUnder(default, before1893))
    }

    @Test
    fun `a default zone of the program without the summer time of its name gives its offset in winter too`() {
        val winter = Instant.parse("2026-01-15T12:00:00Z")
        val withoutSummerTime = SimpleTimeZone(-8 * 60 * 60 * 1000, "America/Los_Angeles")

        assertEquals(offsetOnly(UtcOffset(hours = -8)), currentUnder(withoutSummerTime, winter))
    }

    @Test
    fun `a default zone of the program under a name the JDK lacks gives its offset`() {
        assertEquals("GMT", java.util.TimeZone.getTimeZone("ROC").id)

        assertEquals(offsetOnly(UtcOffset.ZERO), currentUnder(SimpleTimeZone(0, "ROC")))
    }

    @Test
    fun `a default zone of the program at UTC under that name is known`() {
        assertEquals(CurrentZone.Known(TimeZone.UTC), currentUnder(SimpleTimeZone(0, "UTC")))
    }
}
