package com.fromwau.kern.time

import com.fromwau.kern.fuzzy.didYouMean
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.getOrNull
import kotlinx.datetime.DateTimeArithmeticException
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalDateTimeOffsetInfo
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.zoneinfo.Bundled
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

// The README's samples and claims, run so its answers keep matching.
class ReadmeSnippets {
    private val vienna = checkNotNull(timeZoneOf("Europe/Vienna").getOrNull())

    private fun idOf(name: String): String? = timeZoneOf(name).getOrNull()?.id

    private fun assertPrints(
        expected: String,
        value: Any?,
    ) {
        assertEquals(expected, value.toString())
    }

    @Test
    fun `the quick start finds Vienna and converts both ways`() {
        val noon = Instant.parse("2026-07-01T12:00:00Z")
        assertPrints("+02:00", vienna.offsetAt(noon))
        assertPrints("2026-07-01T14:00", noon.toLocalDateTime(vienna))
        val meeting = LocalDateTime.parse("2026-07-01T14:00")
        assertPrints("2026-07-01T12:00:00Z", meeting.toInstant(vienna, TransitionHandler.USE_OFFSET_BEFORE))
        assertPrints("Error(error=Unknown(name=europe/vienna))", timeZoneOf("europe/vienna"))
    }

    @Test
    fun `an offset takes the forms of the table and no other`() {
        listOf("+02:00", "+0200", "+02", "+2").forEach { assertEquals("+02:00", idOf(it), it) }
        listOf("UTC", "GMT", "UT").forEach { prefix ->
            listOf("+02:00", "+0200", "+02", "+2").forEach { assertEquals("$prefix+02:00", idOf("$prefix$it")) }
        }
        listOf("+02:30", "+0230").forEach { assertEquals("+02:30", idOf(it), it) }
        listOf("+2:30", "+230", "+19", "+18:01", "utc").forEach { assertNull(idOf(it), it) }
        assertEquals("+18:00", idOf("+18"))
    }

    @Test
    fun `EST has no summer time and GMT and Etc-GMT offsets have opposite signs`() {
        val summer = Instant.parse("2026-07-01T12:00:00Z")
        val winter = Instant.parse("2026-01-01T12:00:00Z")
        fun offset(
            name: String,
            at: Instant,
        ): String = timeZoneOf(name).getOrNull()?.offsetAt(at).toString()

        assertEquals(listOf("-05:00", "-05:00"), listOf(offset("EST", winter), offset("EST", summer)))
        assertEquals(
            listOf("-05:00", "-04:00"),
            listOf(offset("America/New_York", winter), offset("America/New_York", summer)),
        )
        assertEquals("+05:00", offset("GMT+5", summer))
        assertEquals("-05:00", offset("Etc/GMT+5", summer))
    }

    @Test
    fun `the list of zones holds aliases beside their names and no offsets`() {
        val names = TimeZoneContext.Bundled.availableZoneIds().sorted()
        // The README's count for this table: a new `tzdb` in the catalog may change it there and here.
        assertEquals(597, names.size)
        assertEquals("Africa/Abidjan", names.first())
        assertTrue(names.containsAll(listOf("Asia/Calcutta", "Asia/Kolkata")))
        assertTrue("+02:00" !in names)
    }

    private fun describe(typed: String): String = when (val found = timeZoneOf(typed)) {
        is Ok -> "using ${found.value.id}"
        is Err -> {
            val hint = didYouMean(typed, TimeZoneContext.Bundled.availableZoneIds().sorted())
            if (hint == null) "no time zone '$typed'" else "no time zone '$typed', did you mean '$hint'?"
        }
    }

    @Test
    fun `an unknown name gets the zone it was meant for`() {
        assertEquals("using Europe/Vienna", describe("Europe/Vienna"))
        assertEquals("no time zone 'europe/vienna', did you mean 'Europe/Vienna'?", describe("europe/vienna"))
        assertEquals("no time zone 'Europe/Viena', did you mean 'Europe/Vienna'?", describe("Europe/Viena"))
        assertEquals("no time zone 'Mars/Base'", describe("Mars/Base"))
    }

    @Test
    fun `the current zone falls back to UTC`() {
        val zone = currentTimeZone().getOrElse { TimeZone.UTC }
        assertEquals(Ok(zone), timeZoneOf(zone.id))
        assertEquals(TimeZone.UTC, currentTimeZone { "PST" }.getOrElse { TimeZone.UTC })
    }

    @Test
    fun `an id is saved as written but for an offset in its full form`() {
        assertEquals("US/Pacific", idOf("US/Pacific"))
        assertEquals("+02:00", idOf("+2"))
        assertEquals("GMT", idOf("GMT+0"))
        assertEquals("Z", idOf("+0"))
        assertEquals("Z", idOf("-00:00"))
        listOf("Z", "GMT", "+02:00", "UTC+02:00", "US/Pacific").forEach { assertEquals(it, idOf(it)) }
        assertNotEquals("Europe/Vienna", vienna.toString())
    }

    @Test
    fun `zones are equal by id`() {
        assertEquals(timeZoneOf("+2"), timeZoneOf("+02:00"))
        assertEquals(timeZoneOf("Europe/Vienna"), timeZoneOf("Europe/Vienna"))
        assertNotEquals(timeZoneOf("Asia/Calcutta"), timeZoneOf("Asia/Kolkata"))
        assertNotEquals(timeZoneOf("UTC"), timeZoneOf("Etc/UTC"))
    }

    private fun check(
        local: LocalDateTime,
        zone: TimeZone,
    ): String = when (val info = zone.offsetInfoFor(local)) {
        is LocalDateTimeOffsetInfo.Regular -> "once, at ${info.offset}"
        is LocalDateTimeOffsetInfo.Gap -> "never, clocks go from ${info.offsetBefore} to ${info.offsetAfter}"
        is LocalDateTimeOffsetInfo.Overlap -> "twice, at ${info.offsetBefore} and ${info.offsetAfter}"
    }

    @Test
    fun `a local time happens once never or twice`() {
        assertEquals("once, at +02:00", check(LocalDateTime.parse("2026-07-01T14:00"), vienna))
        assertEquals(
            "never, clocks go from +01:00 to +02:00",
            check(LocalDateTime.parse("2026-03-29T02:30"), vienna),
        )
        assertEquals("twice, at +02:00 and +01:00", check(LocalDateTime.parse("2026-10-25T02:30"), vienna))
    }

    @Test
    fun `the offset before a change answers for a skipped and a repeated local time`() {
        val skipped = LocalDateTime.parse("2026-03-29T02:30").toInstant(vienna, TransitionHandler.USE_OFFSET_BEFORE)
        assertPrints("2026-03-29T01:30:00Z", skipped)
        assertPrints("2026-03-29T03:30", skipped.toLocalDateTime(vienna))
        val twice = LocalDateTime.parse("2026-10-25T02:30").toInstant(vienna, TransitionHandler.USE_OFFSET_BEFORE)
        assertPrints("2026-10-25T00:30:00Z", twice)
    }

    @Test
    fun `toInstant without a handler answers as the offset before a change does`() {
        listOf("2026-03-29T02:30", "2026-10-25T02:30", "2026-07-01T14:00").map(LocalDateTime::parse).forEach { local ->
            @Suppress("DEPRECATION")
            assertEquals(local.toInstant(vienna, TransitionHandler.USE_OFFSET_BEFORE), local.toInstant(vienna))
        }
    }

    @Test
    fun `a day that skips midnight starts before its midnight would be`() {
        val toronto = checkNotNull(timeZoneOf("America/Toronto").getOrNull())
        val date = LocalDate(1919, 3, 31)
        assertPrints("1919-03-31T04:30:00Z", date.atStartOfDayIn(toronto))
        val midnight = date.atTime(0, 0).toInstant(toronto, TransitionHandler.USE_OFFSET_BEFORE)
        assertPrints("1919-03-31T05:00:00Z", midnight)
    }

    @Test
    fun `the next clock change of Vienna is the end of summer time and UTC has none`() {
        val summer = Instant.parse("2026-07-01T12:00:00Z")
        val next = vienna.transitionsAfter(summer).firstOrNull()
        assertPrints("2026-10-25T01:00:00Z", next?.transitionInstant)
        assertEquals("+02:00 to +01:00", "${next?.offsetBefore} to ${next?.offsetAfter}")
        assertNull(timeZoneOf("UTC").getOrNull()?.transitionsAfter(summer)?.firstOrNull())
    }

    @Test
    fun `an instant past the years of LocalDateTime throws and the distant future does not`() {
        val beyond = Instant.fromEpochSeconds(Long.MAX_VALUE)
        assertFailsWith<DateTimeArithmeticException> { beyond.toLocalDateTime(TimeZone.UTC) }
        assertFailsWith<DateTimeArithmeticException> { beyond.toLocalDateTime(vienna) }
        assertFailsWith<DateTimeArithmeticException> { vienna.offsetAt(beyond) }
        assertFailsWith<DateTimeArithmeticException> { vienna.transitionsAfter(beyond).firstOrNull() }
        assertNotNull(Instant.DISTANT_FUTURE.toLocalDateTime(vienna))
    }
}
