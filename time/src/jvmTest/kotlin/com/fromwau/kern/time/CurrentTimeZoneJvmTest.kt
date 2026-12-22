package com.fromwau.kern.time

import com.fromwau.kern.result.getOrNull
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import java.util.SimpleTimeZone
import kotlin.test.Test
import kotlin.test.assertEquals

class CurrentTimeZoneJvmTest {
    private fun currentUnder(default: java.util.TimeZone): CurrentZone {
        val previous = java.util.TimeZone.getDefault()
        java.util.TimeZone.setDefault(default)
        return try {
            currentTimeZone()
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
}
