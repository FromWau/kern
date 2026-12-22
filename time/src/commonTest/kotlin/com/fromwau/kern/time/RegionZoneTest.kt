package com.fromwau.kern.time

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.getOrNull
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.zoneinfo.Bundled
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

class RegionZoneTest {
    private val vienna = checkNotNull(timeZoneOf("Europe/Vienna").getOrNull())

    private fun offsetSeconds(at: String): Int = offsetSeconds(Instant.parse(at))

    private fun offsetOf(
        zone: Zone,
        at: Instant,
    ): UtcOffset = zone.offsetAt(at)

    private fun offsetSeconds(at: Instant): Int = offsetOf(vienna, at).totalSeconds

    @Test
    fun `Vienna answers its offset in winter summer 2050 and 1850`() {
        assertEquals(3600, offsetSeconds("2026-01-15T12:00:00Z"))
        assertEquals(7200, offsetSeconds("2026-07-01T12:00:00Z"))
        assertEquals(7200, offsetSeconds("2050-07-01T12:00:00Z"))
        // Local mean time, +01:05:21.
        assertEquals(3921, offsetSeconds("1850-01-01T00:00:00Z"))
    }

    @Test
    fun `Vienna changes offset at every transition from 1850 to 2100 the JDK lists and nowhere between`() {
        val ends = viennaTransitions.map { it.epochSecond }.drop(1) + Instant.parse("2100-01-01T00:00:00Z").epochSeconds
        viennaTransitions.zip(ends).forEach { (val transition = first, val next = second) ->
            val at = transition.epochSecond
            val justBefore = Instant.fromEpochSeconds(at - 1)
            assertEquals(transition.before, offsetOf(vienna, justBefore).totalSeconds, "before $at")
            assertEquals(transition.after, offsetOf(vienna, Instant.fromEpochSeconds(at)).totalSeconds, "at $at")
            val middle = at + (next - at) / 2
            val inside = Instant.fromEpochSeconds(middle)
            assertEquals(transition.after, offsetOf(vienna, inside).totalSeconds, "at $middle")
        }
    }

    @Test
    fun `an instant at the limits of Instant has an offset of Vienna`() {
        val offsets = 3600..7200
        assertTrue(offsetSeconds(Instant.fromEpochSeconds(Long.MAX_VALUE)) in offsets)
        assertTrue(offsetSeconds(Instant.fromEpochSeconds(Long.MIN_VALUE)) in offsets)
        assertTrue(offsetSeconds(Instant.DISTANT_FUTURE) in offsets)
        assertTrue(offsetSeconds(Instant.DISTANT_PAST) in offsets)
    }

    @Test
    fun `a local time at the limits of LocalDateTime has an instant in Vienna`() {
        val first = LocalDateTime(-999_999_999, 1, 1, 0, 0)
        val last = LocalDateTime(999_999_999, 12, 31, 23, 59, 59, 999_999_999)
        assertEquals(first, first.toInstant(vienna).toLocalDateTime(vienna).getOrNull())
        assertEquals(last, last.toInstant(vienna).toLocalDateTime(vienna).getOrNull())
    }

    @Test
    fun `every zone of the database answers its offset and local times`() {
        val instants = listOf(Instant.DISTANT_PAST, Instant.parse("1850-01-01T00:00:00Z"), Instant.fromEpochSeconds(0)) +
            listOf(Instant.parse("2026-07-01T12:00:00Z"), Instant.parse("2100-01-01T00:00:00Z"), Instant.DISTANT_FUTURE)
        val ids = TimeZoneContext.Bundled.availableZoneIds()
        assertTrue(ids.size > 500, "${ids.size} zones")
        ids.forEach { id ->
            val zone = checkNotNull(timeZoneOf(id).getOrNull()) { id }
            // GMT+0 and GMT-0 read as offsets, which take their own form.
            assertEquals(if (id == "GMT+0" || id == "GMT-0") "GMT" else id, zone.id)
            instants.forEach { instant ->
                val local = checkNotNull(instant.toLocalDateTime(zone).getOrNull()) { "$id at $instant" }
                assertEquals(local, local.toInstant(zone).toLocalDateTime(zone).getOrNull(), "$id at $instant")
            }
        }
    }

    @Test
    fun `a name in another casing is unknown`() {
        listOf("europe/vienna", "Europe/vienna", "EUROPE/VIENNA", "us/pacific").forEach { name ->
            assertEquals(Err(TimeZoneError.Unknown(name)), timeZoneOf(name))
        }
    }

    @Test
    fun `a link IANA dropped is unknown`() {
        val dropped = listOf(
            "US/Pacific-New",
            "Canada/East-Saskatchewan",
            "SystemV/AST4",
            "SystemV/AST4ADT",
            "SystemV/CST6",
            "SystemV/CST6CDT",
            "SystemV/EST5",
            "SystemV/EST5EDT",
            "SystemV/HST10",
            "SystemV/MST7",
            "SystemV/MST7MDT",
            "SystemV/PST8",
            "SystemV/PST8PDT",
            "SystemV/YST9",
            "SystemV/YST9YDT",
        )
        dropped.forEach { name ->
            assertEquals(Err(TimeZoneError.Unknown(name)), timeZoneOf(name))
        }
    }

    @Test
    fun `a legacy three letter name of ICU and the JDK is unknown`() {
        listOf("PST", "IST", "AET", "Factory").forEach { name ->
            assertEquals(Err(TimeZoneError.Unknown(name)), timeZoneOf(name))
        }
    }

    @Test
    fun `the zones IANA names by their abbreviation are found`() {
        listOf("EST", "HST", "MST", "ROC").forEach { name ->
            assertEquals(name, timeZoneOf(name).getOrNull()?.id)
        }
    }

    @Test
    fun `an alias of IANA is found with the rules of its zone`() {
        val calcutta = checkNotNull(timeZoneOf("Asia/Calcutta").getOrNull())
        assertEquals(19800, offsetOf(calcutta, Instant.parse("2026-07-01T12:00:00Z")).totalSeconds)
    }

    @Test
    fun `a name the database lacks is unknown`() {
        listOf("Mars/Base", "Europe/Vienna ", "").forEach { name ->
            assertEquals(Err(TimeZoneError.Unknown(name)), timeZoneOf(name))
        }
    }

    @Test
    fun `a path out of the database is unknown`() {
        listOf("../../etc/passwd", "/etc/passwd", "Europe/../../../etc/passwd").forEach { name ->
            assertEquals(Err(TimeZoneError.Unknown(name)), timeZoneOf(name))
        }
    }

    @Test
    fun `a zone is named as it was asked for`() {
        assertEquals("Europe/Vienna", vienna.id)
    }

    @Test
    fun `a link keeps the name it was asked for and the rules of its zone`() {
        val pacific = checkNotNull(timeZoneOf("US/Pacific").getOrNull())
        assertEquals("US/Pacific", pacific.id)
        assertEquals(-25200, offsetOf(pacific, Instant.parse("2026-07-01T12:00:00Z")).totalSeconds)
    }

    @Test
    fun `a local time in the spring gap takes the offset before it`() {
        val instant = LocalDateTime.parse("2026-03-29T02:30").toInstant(vienna)
        assertEquals(Instant.parse("2026-03-29T01:30:00Z"), instant)
        assertEquals(LocalDateTime.parse("2026-03-29T03:30"), instant.toLocalDateTime(vienna).getOrNull())
    }

    @Test
    fun `a local time in the autumn overlap takes the earlier instant`() {
        val instant = LocalDateTime.parse("2026-10-25T02:30").toInstant(vienna)
        assertEquals(Instant.parse("2026-10-25T00:30:00Z"), instant)
        assertEquals(LocalDateTime.parse("2026-10-25T02:30"), instant.toLocalDateTime(vienna).getOrNull())
        assertEquals(UtcOffset(hours = 2), offsetOf(vienna, instant))
    }

    @Test
    fun `a local time with one instant round trips`() {
        val local = LocalDateTime.parse("2026-07-01T14:00")
        val instant = local.toInstant(vienna)
        assertEquals(Instant.parse("2026-07-01T12:00:00Z"), instant)
        assertEquals(local, instant.toLocalDateTime(vienna).getOrNull())
    }
}
