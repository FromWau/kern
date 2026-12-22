package com.fromwau.kern.time

import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrNull
import kotlinx.datetime.DateTimeArithmeticException
import kotlinx.datetime.FixedOffsetTimeZone
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalDateTimeOffsetInfo
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.atTime
import kotlinx.datetime.format
import kotlinx.datetime.format.DateTimeComponents
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.zoneinfo.Bundled
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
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
        assertEquals("+02:30:15", idOf("+02:30:15"))
        listOf("Z", "z", "+00:00").forEach { assertEquals("Z", idOf(it), it) }
        listOf("+2:30", "+5:30", "+230", "utc+2", "gmt+2", "−5", "+19", "+18:01", "utc")
            .forEach { assertNull(idOf(it), it) }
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

    private fun timeZoneTyped(text: String): Result<TimeZone, TimeZoneError.Unknown> {
        val typed = text.trim()
        val listed = TimeZoneContext.Bundled.availableZoneIds().firstOrNull { it.equals(typed, ignoreCase = true) }
        return timeZoneOf(listed ?: typed)
    }

    @Test
    fun `a typed name is found in any casing`() {
        val names = TimeZoneContext.Bundled.availableZoneIds()
        assertEquals(names.size, names.map { it.lowercase() }.toSet().size)
        names.forEach { assertEquals(timeZoneOf(it), timeZoneTyped(it.lowercase())) }
        assertEquals("Europe/Vienna", timeZoneTyped(" europe/vienna").getOrNull()?.id)
        assertEquals("UTC", timeZoneTyped("utc").getOrNull()?.id)
        assertEquals("+02:00", timeZoneTyped("+2").getOrNull()?.id)
        assertPrints("Error(error=Unknown(name=utc+2))", timeZoneTyped("utc+2"))
    }

    private fun search(typed: String): List<String> {
        val wanted = searchable(typed)
        return TimeZoneContext.Bundled.availableZoneIds()
            .filter { '/' in it && !it.startsWith("Etc/") && wanted in searchable(it) }
            .sortedWith(compareBy({ !searchable(it.substringAfterLast('/')).startsWith(wanted) }, { it }))
    }

    private fun searchable(text: String): String = text.lowercase().filter { it.isLetterOrDigit() || it == '/' }

    @Test
    fun `a search finds the zones that hold what was typed`() {
        assertPrints("[America/Port-au-Prince]", search("port au prince"))
        assertPrints("[America/St_Johns]", search("st. johns"))
        assertPrints("[Asia/Istanbul, Europe/Istanbul, America/Boa_Vista, Indian/Christmas]", search("ist"))
        assertPrints("[]", search("munich"))
    }

    @Test
    fun `a day the clocks skip whole resolves to the next so a daily loop meets it twice`() {
        val apia = checkNotNull(timeZoneOf("Pacific/Apia").getOrNull())
        val days = listOf(LocalDate(2011, 12, 29), LocalDate(2011, 12, 30), LocalDate(2011, 12, 31))
        val noons = days.map { it.atTime(12, 0).toInstant(apia, TransitionHandler.USE_OFFSET_BEFORE) }
        assertPrints("2011-12-31T12:00", noons[1].toLocalDateTime(apia))
        assertEquals(noons[2], noons[1])
        assertEquals(2, noons.distinct().size)
    }

    @Test
    fun `a time skipped late in the evening lands on the next date`() {
        val nuuk = checkNotNull(timeZoneOf("America/Nuuk").getOrNull())
        val evening = LocalDate(2026, 3, 28).atTime(23, 30)
        val rings = evening.toInstant(nuuk, TransitionHandler.USE_OFFSET_BEFORE)
        assertPrints("2026-03-29T01:30:00Z", rings)
        assertPrints("2026-03-29T00:30", rings.toLocalDateTime(nuuk))
    }

    @Test
    fun `a landing in the repeated hour has two instants`() {
        val london = checkNotNull(timeZoneOf("Europe/London").getOrNull())
        val takeoff = Instant.parse("2026-10-25T00:45:00Z")
        assertPrints("2026-10-25T01:45", takeoff.toLocalDateTime(london))
        val landing = LocalDateTime.parse("2026-10-25T02:30")
        val info = assertIs<LocalDateTimeOffsetInfo.Overlap>(vienna.offsetInfoFor(landing))
        assertPrints("-15m", landing.toInstant(info.offsetBefore) - takeoff)
        assertPrints("45m", landing.toInstant(info.offsetAfter) - takeoff)
        val before = landing.toInstant(vienna, TransitionHandler.USE_OFFSET_BEFORE)
        assertEquals(landing.toInstant(info.offsetBefore), before)
    }

    @Test
    fun `an instant prints with its offset`() {
        val noon = Instant.parse("2026-07-01T12:00:00Z")
        val format = DateTimeComponents.Formats.ISO_DATE_TIME_OFFSET
        assertEquals("2026-07-01T14:00:00+02:00", noon.format(format, vienna.offsetAt(noon)))
    }

    @Test
    fun `REJECT_TRANSITIONS throws for a skipped and a repeated local time`() {
        listOf("2026-03-29T02:30", "2026-10-25T02:30").map(LocalDateTime::parse).forEach { local ->
            assertFailsWith<IllegalArgumentException> { local.toInstant(vienna, TransitionHandler.REJECT_TRANSITIONS) }
        }
    }

    private fun settingLine(current: CurrentZone): String = when (current) {
        is CurrentZone.Known -> "Your time zone: ${current.zone.id}"
        is CurrentZone.OffsetOnly -> "Your time zone is not known. Times are shown at ${current.zone.offset}."
    }

    @Test
    fun `the current zone is known or an offset and converts either way`() {
        assertEquals("Your time zone: Europe/Vienna", settingLine(CurrentZone.Known(vienna)))
        val offsetOnly = CurrentZone.OffsetOnly(FixedOffsetTimeZone(UtcOffset(hours = -8)), unknownName = "PST")
        assertEquals("Your time zone is not known. Times are shown at -08:00.", settingLine(offsetOnly))
        assertNotNull(Clock.System.now().toLocalDateTime(currentTimeZone().zone))
        val toSave = (currentTimeZone() as? CurrentZone.Known)?.zone?.id
        assertEquals(toSave, toSave?.let(::idOf))
    }

    @Test
    fun `an id is saved as written but for an offset in its full form`() {
        assertEquals("US/Pacific", idOf("US/Pacific"))
        assertEquals("+02:00", idOf("+2"))
        val changed = TimeZoneContext.Bundled.availableZoneIds().filter { idOf(it) != it }
        assertEquals(setOf("GMT+0", "GMT-0"), changed.toSet())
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
        val before = Instant.fromEpochSeconds(Long.MIN_VALUE)
        assertFailsWith<DateTimeArithmeticException> { before.toLocalDateTime(vienna) }
        assertNotNull(vienna.offsetAt(before))
    }
}
