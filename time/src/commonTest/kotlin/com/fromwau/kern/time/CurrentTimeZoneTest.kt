package com.fromwau.kern.time

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.getOrNull
import kotlinx.datetime.IllegalTimeZoneException
import kotlin.test.Test
import kotlin.test.assertEquals

class CurrentTimeZoneTest {
    @Test
    fun `the zone the system names comes from the bundled database`() {
        assertEquals(timeZoneOf("Europe/Vienna"), currentTimeZone { "Europe/Vienna" })
    }

    @Test
    fun `an offset the system names is a zone of that offset`() {
        assertEquals("GMT+05:00", currentTimeZone { "GMT+05:00" }.getOrNull()?.id)
    }

    @Test
    fun `a name of the system the database lacks is unknown by that name`() {
        listOf("PST", "SystemV/EST5", "Etc/Unknown", "").forEach { name ->
            assertEquals(Err(TimeZoneError.Unknown(name)), currentTimeZone { name })
        }
    }

    @Test
    fun `a system that names no zone has an unnamed current zone`() {
        assertEquals(Err(TimeZoneError.CurrentUnnamed), currentTimeZone { null })
    }

    @Test
    fun `a throw of kotlinx-datetime for a zone it cannot name is an unnamed current zone`() {
        val noKnownFile = currentTimeZone { throw IllegalTimeZoneException("no zone for /etc/localtime") }
        val noIanaName = currentTimeZone { throw IllegalStateException("no IANA name") }

        assertEquals(Err(TimeZoneError.CurrentUnnamed), noKnownFile)
        assertEquals(Err(TimeZoneError.CurrentUnnamed), noIanaName)
    }
}
