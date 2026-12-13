package com.fromwau.kern.time

import com.fromwau.kern.result.Ok
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.datetime.offsetAt
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class OffsetLookupRulesTest {
    // The rule JS and wasmJs use, fed the JDK's offsets, against kotlinx-datetime's own answer from the JDK's rules.
    @Test
    fun `a local time near each Vienna transition gets the instant kotlinx-datetime gives`() {
        val kotlinx = TimeZone.of("Europe/Vienna")
        val lookup = OffsetLookupRules { Ok(kotlinx.offsetAt(it)) }
        viennaTransitions.forEach { transition ->
            val at = Instant.fromEpochSeconds(transition.epochSecond)
            (-12..12).map { at + (it * 15).minutes }.forEach { near ->
                // A clock on either offset, so the local times in a gap or an overlap are among them.
                val clocks = listOf(transition.before, transition.after).map { UtcOffset(seconds = it).asTimeZone() }
                clocks.map { near.toLocalDateTime(it) }.forEach { local ->
                    assertEquals(Ok(local.toInstant(kotlinx)), lookup.instantOf(local), "$local")
                }
            }
        }
    }
}
