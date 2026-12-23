package com.fromwau.kern.time

import com.fromwau.kern.result.getOrNull
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toInstant
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toJavaLocalDateTime
import kotlinx.datetime.toJavaZoneId
import java.time.ZoneId
import java.time.zone.ZoneRulesException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Instant
import kotlin.time.toKotlinInstant

// What the README says to those who come from java.time, run against java.time itself.
class JavaTimeReadmeSnippets {
    private fun zoneOf(name: String): TimeZone = checkNotNull(timeZoneOf(name).getOrNull())

    @Test
    fun `atZone answers as the offset before a change does`() {
        listOf("2026-03-29T02:30", "2026-10-25T02:30", "2026-07-01T14:00").map(LocalDateTime::parse).forEach { local ->
            val java = local.toJavaLocalDateTime().atZone(ZoneId.of("Europe/Vienna")).toInstant()

            val kotlin = local.toInstant(zoneOf("Europe/Vienna"), TransitionHandler.USE_OFFSET_BEFORE)

            assertEquals(java.toKotlinInstant(), kotlin)
        }
    }

    @Test
    fun `a day starts when java-time says so`() {
        val days = mapOf(
            "Europe/Vienna" to LocalDate(2026, 3, 29),
            "America/Toronto" to LocalDate(1919, 3, 31),
            "Pacific/Apia" to LocalDate(2011, 12, 30),
        )
        days.forEach { (val name = key, val date = value) ->
            val java = date.toJavaLocalDate().atStartOfDay(ZoneId.of(name)).toInstant()

            assertEquals(java.toKotlinInstant(), date.atStartOfDayIn(zoneOf(name)), name)
        }
    }

    @Test
    fun `the next clock change is the one of java-time`() {
        val summer = Instant.parse("2026-07-01T12:00:00Z")
        val java = ZoneId.of("Europe/Vienna").rules.nextTransition(java.time.Instant.parse("2026-07-01T12:00:00Z"))

        val next = zoneOf("Europe/Vienna").transitionsAfter(summer).first()

        assertEquals(java.instant.toKotlinInstant(), next.transitionInstant)
    }

    @Test
    fun `toJavaZoneId throws for the names java-time refuses`() {
        listOf("EST", "MST", "HST", "ROC").forEach { name ->
            assertFailsWith<ZoneRulesException>(name) { zoneOf(name).toJavaZoneId() }
        }
    }
}
