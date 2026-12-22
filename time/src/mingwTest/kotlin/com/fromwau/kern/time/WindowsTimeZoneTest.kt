package com.fromwau.kern.time

import com.fromwau.kern.result.getOrNull
import kotlinx.datetime.UtcOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class WindowsTimeZoneTest {
    private val winter = Instant.parse("2026-01-15T12:00:00Z")

    private fun setting(
        keyName: String,
        hours: Int,
        summerTimeOff: Boolean = false,
    ): WindowsSetting = WindowsSetting(keyName, UtcOffset(hours = hours), summerTimeOff)

    private fun known(name: String): CurrentZone = CurrentZone.Known(checkNotNull(timeZoneOf(name).getOrNull()))

    @Test
    fun `a key with an IANA name is that zone`() {
        val berlin = setting("W. Europe Standard Time", hours = 1)

        assertEquals(known("Europe/Berlin"), berlin.timeZone(ianaName = "Europe/Berlin", now = winter))
    }

    @Test
    fun `a key without an IANA name gives the offset of the clock and its own name`() {
        val nowhere = setting("Nowhere Standard Time", hours = 3)
        val unnamed = setting("", hours = 3)

        assertEquals(
            offsetOnly(UtcOffset(hours = 3), unknownName = "Nowhere Standard Time"),
            nowhere.timeZone(ianaName = null, now = winter),
        )
        assertEquals(offsetOnly(UtcOffset(hours = 3)), unnamed.timeZone(ianaName = null, now = winter))
    }

    @Test
    fun `a change between two readings of the clock does not hide the zone`() {
        val answers = ArrayDeque(listOf(offsetOnly(UtcOffset(hours = 2)), known("Europe/Berlin")))
        assertEquals(known("Europe/Berlin"), knownOnSecondReading { answers.removeFirst() })

        var readings = 0
        val offset = knownOnSecondReading {
            readings++
            offsetOnly(UtcOffset(hours = 3))
        }
        assertEquals(offsetOnly(UtcOffset(hours = 3)), offset)
        assertEquals(2, readings)
    }

    @Test
    fun `summer time switched off leaves only the offset of a zone that has it`() {
        val berlin = setting("W. Europe Standard Time", hours = 1, summerTimeOff = true)
        val tokyo = setting("Tokyo Standard Time", hours = 9, summerTimeOff = true)

        assertEquals(offsetOnly(UtcOffset(hours = 1)), berlin.timeZone(ianaName = "Europe/Berlin", now = winter))
        assertEquals(known("Asia/Tokyo"), tokyo.timeZone(ianaName = "Asia/Tokyo", now = winter))
    }
}
