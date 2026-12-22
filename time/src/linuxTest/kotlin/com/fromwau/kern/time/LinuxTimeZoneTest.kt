package com.fromwau.kern.time

import com.fromwau.kern.result.getOrNull
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class LinuxTimeZoneTest {
    private val winter = Instant.parse("2026-01-15T12:00:00Z")
    private val april = Instant.parse("2026-04-15T12:00:00Z")
    private val clock = UtcOffset(hours = -5)

    /** A system whose C library runs at [offset] whatever the settings, as one without tzdata may. */
    private inner class Settings(
        override val tz: String? = null,
        private val links: Map<String, String> = emptyMap(),
        private val files: Map<String, String> = emptyMap(),
        private val offset: (Instant) -> UtcOffset = { clock },
        override val tzdir: String? = null,
    ) : PosixZoneSettings {
        override fun linkTarget(path: String): String? = links[path]

        override fun exists(path: String): Boolean = path in files

        override fun text(path: String): String? = files[path]

        override fun offsetAt(instant: Instant): UtcOffset = offset(instant)
    }

    private fun zone(name: String): TimeZone = checkNotNull(timeZoneOf(name).getOrNull())

    private fun known(name: String): CurrentZone = CurrentZone.Known(zone(name))

    private fun assertTz(
        expected: CurrentZone,
        tz: String,
    ) {
        assertEquals(expected, Settings(tz = tz).linuxTimeZone(winter), "TZ=$tz")
    }

    private fun assertLocaltimeLink(
        expected: CurrentZone,
        vararg links: Pair<String, String>,
    ) {
        assertEquals(expected, Settings(links = mapOf(*links)).linuxTimeZone(winter), links.toList().toString())
    }

    @Test
    fun `TZ names a zone with or without a colon a path or the posix and right folders`() {
        listOf(
            "Asia/Tokyo",
            ":Asia/Tokyo",
            "posix/Asia/Tokyo",
            "right/Asia/Tokyo",
            "/usr/share/zoneinfo/Asia/Tokyo",
            ":/usr/share/zoneinfo/Asia/Tokyo",
        ).forEach { assertTz(known("Asia/Tokyo"), it) }
        assertTz(known("EST5EDT"), "EST5EDT")
        assertTz(known("Etc/GMT+3"), "Etc/GMT+3")
    }

    @Test
    fun `an empty TZ is UTC`() {
        listOf("", ":", "UTC").forEach { assertTz(CurrentZone.Known(TimeZone.UTC), it) }
    }

    @Test
    fun `a rule in TZ gives the offset of the clock and names no zone`() {
        listOf("EST5", "EST5EDT,M3.2.0,M11.1.0", "<-03>3", "GMT+3", "UTC+2", "CET-1CEST").forEach {
            assertTz(offsetOnly(clock), it)
        }
    }

    @Test
    fun `a name in TZ the database lacks is kept`() {
        listOf("Foo/Bar", "europe/vienna", "PST", "+2").forEach { assertTz(offsetOnly(clock, unknownName = it), it) }
        assertTz(offsetOnly(clock, unknownName = "Foo/Bar"), "/usr/share/zoneinfo/Foo/Bar")
        assertTz(offsetOnly(clock), "/home/me/zone")
    }

    @Test
    fun `TZ goes before the link of the system and may name it`() {
        val links = mapOf(LOCALTIME to "/usr/share/zoneinfo/Europe/Vienna")

        assertEquals(known("Asia/Tokyo"), Settings(tz = "Asia/Tokyo", links = links).linuxTimeZone(winter))
        assertEquals(known("Europe/Vienna"), Settings(tz = ":/etc/localtime", links = links).linuxTimeZone(winter))
    }

    @Test
    fun `the link of the system names its zone though the file is missing`() {
        listOf(
            "/usr/share/zoneinfo/Asia/Tokyo",
            "../usr/share/zoneinfo/Asia/Tokyo",
            "/usr/share/zoneinfo/posix/Asia/Tokyo",
            "/usr/share/zoneinfo/right/Asia/Tokyo",
            "/etc/zoneinfo/Asia/Tokyo",
        ).forEach { assertLocaltimeLink(known("Asia/Tokyo"), LOCALTIME to it) }
    }

    @Test
    fun `a link to a link names the zone of the last`() {
        assertLocaltimeLink(
            known("Asia/Tokyo"),
            LOCALTIME to "static/localtime",
            "/etc/static/localtime" to "/nix/store/x-tzdata/share/zoneinfo/Asia/Tokyo",
        )
        assertLocaltimeLink(
            known("Asia/Tokyo"),
            LOCALTIME to "/usr/share/zoneinfo/localtime",
            "/usr/share/zoneinfo/localtime" to "Asia/Tokyo",
        )
    }

    @Test
    fun `a link without a known zone gives the offset of the clock`() {
        assertLocaltimeLink(offsetOnly(clock, unknownName = "Foo"), LOCALTIME to "/usr/share/zoneinfo/Foo")
        assertLocaltimeLink(offsetOnly(clock), LOCALTIME to "/srv/zone")
        assertLocaltimeLink(offsetOnly(clock), LOCALTIME to "/etc/other", "/etc/other" to LOCALTIME)
    }

    @Test
    fun `no TZ and no localtime is UTC`() {
        assertEquals(CurrentZone.Known(TimeZone.UTC), Settings().linuxTimeZone(winter))
    }

    @Test
    fun `a copied zone file is the zone etc timezone names when the clock follows it`() {
        val files = mapOf(LOCALTIME to "TZif2", TIMEZONE to "Europe/London\n")
        val london = zone("Europe/London")

        assertEquals(known("Europe/London"), Settings(files = files, offset = london::offsetAt).linuxTimeZone(winter))
        // A winter of London runs at the offset of UTC, so only the summer tells them apart.
        val runningAtUtc = Settings(files = files, offset = { UtcOffset.ZERO })
        assertEquals(offsetOnly(UtcOffset.ZERO), runningAtUtc.linuxTimeZone(winter))
    }

    @Test
    fun `a copied zone file without a known name gives the offset of the clock`() {
        assertEquals(offsetOnly(clock), Settings(files = mapOf(LOCALTIME to "TZif2")).linuxTimeZone(winter))
        val named = Settings(files = mapOf(LOCALTIME to "TZif2", TIMEZONE to "Foo/Bar\n"))
        assertEquals(offsetOnly(clock, unknownName = "Foo/Bar"), named.linuxTimeZone(winter))
    }

    /** A system whose clock runs in [clockZone] while a link names [linked], whose file exists. */
    private fun linkedTo(
        linked: String,
        clockZone: String,
    ): Settings = linkedTo(linked, zone(clockZone)::offsetAt)

    private fun linkedTo(
        linked: String,
        offset: (Instant) -> UtcOffset,
    ): Settings {
        val file = "/usr/share/zoneinfo/$linked"
        return Settings(
            links = mapOf(LOCALTIME to file),
            files = mapOf(LOCALTIME to "TZif2", file to "TZif2"),
            offset = offset,
        )
    }

    @Test
    fun `a link whose file holds another zone gives the offset of the clock`() {
        // As a container runs with the host's localtime mounted over the file its own link leads to.
        assertEquals(offsetOnly(UtcOffset(hours = 1)), linkedTo("Etc/UTC", "Europe/Vienna").linuxTimeZone(winter))
        assertEquals(offsetOnly(UtcOffset(hours = 9)), linkedTo("Etc/UTC", "Asia/Tokyo").linuxTimeZone(winter))
        assertEquals(known("Europe/Vienna"), linkedTo("Europe/Vienna", "Europe/Vienna").linuxTimeZone(winter))
    }

    @Test
    fun `a zone in TZ whose file holds another gives the offset of the clock`() {
        val file = "/usr/share/zoneinfo/Etc/UTC"
        val tokyo = zone("Asia/Tokyo")

        listOf("Etc/UTC", ":Etc/UTC", file).forEach { tz ->
            val settings = Settings(tz = tz, files = mapOf(file to "TZif2"), offset = tokyo::offsetAt)
            assertEquals(offsetOnly(UtcOffset(hours = 9)), settings.linuxTimeZone(winter), "TZ=$tz")
        }
    }

    @Test
    fun `two zones that part for only days or in another season are told apart in any month`() {
        listOf(
            "Europe/London" to "Africa/Lagos",
            "America/New_York" to "America/Puerto_Rico",
            "Europe/Athens" to "Asia/Jerusalem",
        ).forEach { (val named = first, val running = second) ->
            val copied = Settings(
                files = mapOf(LOCALTIME to "TZif2", TIMEZONE to "$named\n"),
                offset = zone(running)::offsetAt,
            )
            val months = List(12) { april + (it * 30).days }
            months.forEach { now ->
                val expected = offsetOnly(zone(running).offsetAt(now))
                assertEquals(expected, copied.linuxTimeZone(now), "copied, $named named, $running at $now")
                assertEquals(expected, linkedTo(named, running).linuxTimeZone(now), "$named linked, $running at $now")
            }
        }
    }

    @Test
    fun `a clock that parts for four weeks a year is told from a zone that never does in any month`() {
        val plusOne = UtcOffset(hours = 1)
        val fourWeeksBack = { at: Instant ->
            val start = LocalDate(at.toLocalDateTime(TimeZone.UTC).year, 2, 10).atStartOfDayIn(TimeZone.UTC)
            if (at >= start && at < start + 28.days) UtcOffset.ZERO else plusOne
        }

        List(12) { april + (it * 30).days }.forEach { now ->
            val settings = linkedTo("Africa/Lagos", fourWeeksBack)
            assertEquals(offsetOnly(fourWeeksBack(now)), settings.linuxTimeZone(now), "at $now")
        }
    }

    @Test
    fun `a zone whose older data parts from the table only next winter is known`() {
        val spring = Instant.parse("2027-05-01T12:00:00Z")
        val vienna = zone("Europe/Vienna")
        val olderData = { at: Instant ->
            if (at < Instant.parse("2027-10-01T00:00:00Z")) vienna.offsetAt(at) else UtcOffset(hours = 2)
        }

        assertEquals(known("Europe/Vienna"), linkedTo("Europe/Vienna", olderData).linuxTimeZone(spring))
    }

    @Test
    fun `a zone whose clock agrees from now on is known though no past year did`() {
        val spring = Instant.parse("2027-05-01T12:00:00Z")
        val vienna = zone("Europe/Vienna")
        val agreeingAhead = { at: Instant -> if (at >= spring) vienna.offsetAt(at) else UtcOffset(hours = 5) }

        assertEquals(known("Europe/Vienna"), linkedTo("Europe/Vienna", agreeingAhead).linuxTimeZone(spring))
    }

    @Test
    fun `a zone whose clock agreed in one of the last five whole years is known`() {
        val spring = Instant.parse("2027-05-01T12:00:00Z")
        val vienna = zone("Europe/Vienna")
        fun agreeingIn(year: Int) = { at: Instant ->
            val offset = vienna.offsetAt(at)
            val agrees = at == spring || at.toLocalDateTime(TimeZone.UTC).year == year
            if (agrees) offset else UtcOffset(seconds = offset.totalSeconds + 3600)
        }

        (2022..2026).forEach { year ->
            val settings = linkedTo("Europe/Vienna", agreeingIn(year))
            assertEquals(known("Europe/Vienna"), settings.linuxTimeZone(spring), "$year")
        }
        assertEquals(
            offsetOnly(UtcOffset(hours = 2)),
            linkedTo("Europe/Vienna", agreeingIn(2021)).linuxTimeZone(spring),
        )
    }

    @Test
    fun `a zone whose older data is wrong right now gives the offset of the clock`() {
        val vienna = zone("Europe/Vienna")
        val olderData = { at: Instant ->
            if (at < Instant.parse("2026-01-01T00:00:00Z")) vienna.offsetAt(at) else UtcOffset(hours = 3)
        }

        assertEquals(offsetOnly(UtcOffset(hours = 3)), linkedTo("Europe/Vienna", olderData).linuxTimeZone(winter))
    }

    @Test
    fun `a zone of another name that agrees right now but in no year gives the offset of the clock`() {
        val december = Instant.parse("2026-12-22T12:00:00Z")
        val july = Instant.parse("2026-07-15T12:00:00Z")

        assertEquals(offsetOnly(UtcOffset(hours = 1)), linkedTo("Etc/UTC", "Europe/Vienna").linuxTimeZone(december))
        assertEquals(offsetOnly(UtcOffset.ZERO), linkedTo("Europe/London", "Etc/UTC").linuxTimeZone(december))
        assertEquals(offsetOnly(UtcOffset(hours = 1)), linkedTo("Europe/London", "Africa/Lagos").linuxTimeZone(july))
    }

    @Test
    fun `Vancouver on the clock of Los Angeles is known in a summer after they parted`() {
        // Accepted: such a clock looks just like Vancouver's own on a host with data from before Vancouver gave up
        // changing its clocks, and dropping the zone of every such host is worse than this rare wrong name.
        val july = Instant.parse("2027-07-15T12:00:00Z")

        assertEquals(
            known("America/Vancouver"),
            linkedTo("America/Vancouver", "America/Los_Angeles").linuxTimeZone(july),
        )
    }

    @Test
    fun `a clock with leap seconds follows its zone`() {
        val vienna = zone("Europe/Vienna")

        listOf(27.seconds, -27.seconds).forEach { shift ->
            val settings = Settings(
                tz = "right/Europe/Vienna",
                files = mapOf("/usr/share/zoneinfo/right/Europe/Vienna" to "TZif2"),
                offset = { vienna.offsetAt(it + shift) },
            )
            assertEquals(known("Europe/Vienna"), settings.linuxTimeZone(winter), "$shift")
        }
    }

    @Test
    fun `TZDIR is the folder of the zones TZ names`() {
        val tokyoClock = zone("Asia/Tokyo")::offsetAt
        fun settings(
            tz: String,
            tzdir: String?,
        ) = Settings(tz = tz, tzdir = tzdir, files = mapOf("/opt/zones/Etc/UTC" to "TZif2"), offset = tokyoClock)

        assertEquals(offsetOnly(UtcOffset(hours = 9)), settings("Etc/UTC", "/opt/zones").linuxTimeZone(winter))
        assertEquals(offsetOnly(UtcOffset(hours = 9)), settings("Etc/UTC", "/opt/zones/").linuxTimeZone(winter))
        assertEquals(known("Asia/Tokyo"), settings("/opt/zones/Asia/Tokyo", "/opt/zones").linuxTimeZone(winter))
        // Without TZDIR the file is looked for in the usual folder, where it is missing.
        listOf(null, "").forEach { assertEquals(known("Etc/UTC"), settings("Etc/UTC", it).linuxTimeZone(winter)) }
    }

    @Test
    fun `repeated slashes in TZ do not hide the zone`() {
        listOf("Europe//Vienna", ":Europe//Vienna", "posix//Europe/Vienna").forEach {
            assertTz(known("Europe/Vienna"), it)
        }
    }

    @Test
    fun `the rule UTC0 is UTC`() {
        listOf("UTC0", "UTC+0", "UTC-0", ":UTC0", "UTC00", "UTC0:00", "UTC+00:00:00").forEach {
            assertTz(CurrentZone.Known(TimeZone.UTC), it)
        }
    }

    @Test
    fun `repeated slashes in a path do not hide the zone`() {
        assertLocaltimeLink(known("Asia/Tokyo"), LOCALTIME to "/usr/share/zoneinfo//Asia/Tokyo")
        assertLocaltimeLink(known("Asia/Tokyo"), LOCALTIME to "/usr/share//zoneinfo/Asia//Tokyo")
    }

    @Test
    fun `blank and comment lines of etc timezone are skipped`() {
        val files = mapOf(LOCALTIME to "TZif2", TIMEZONE to "\n# set by the installer\n  Asia/Tokyo\n")

        assertEquals(
            known("Asia/Tokyo"),
            Settings(files = files, offset = zone("Asia/Tokyo")::offsetAt).linuxTimeZone(winter),
        )
    }
}
