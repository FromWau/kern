package com.fromwau.kern.time

import com.fromwau.kern.result.getOrNull
import kotlinx.datetime.UtcOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class WasiTimeZoneTest {
    private val now = Instant.parse("2026-12-25T12:00:00Z")

    private fun known(id: String): CurrentZone = CurrentZone.Known(checkNotNull(timeZoneOf(id).getOrNull()))

    @Test
    fun `TZ names the zone by its name or its file`() = assertEquals(
        List(3) { known("Europe/Vienna") },
        listOf("Europe/Vienna", ":Europe/Vienna", "/usr/share/zoneinfo/Europe/Vienna").map { wasiTimeZone(it, now) },
    )

    @Test
    fun `no TZ or an empty one is UTC`() =
        assertEquals(List(2) { known("UTC") }, listOf(null, "").map { wasiTimeZone(it, now) })

    @Test
    fun `a name the database lacks is kept and a rule names no zone and both run at the clock of WASI`() = assertEquals(
        listOf(offsetOnly(UtcOffset.ZERO, unknownName = "Mars/Base"), offsetOnly(UtcOffset.ZERO)),
        listOf("Mars/Base", "EST5EDT,M3.2.0,M11.1.0").map { wasiTimeZone(it, now) },
    )
}
