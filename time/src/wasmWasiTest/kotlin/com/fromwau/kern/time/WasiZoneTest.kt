package com.fromwau.kern.time

import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.isSuccess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WasiZoneTest {
    @Test
    fun `a region zone is unsupported on WASI`() {
        val unsupported = Err(TimeZoneError.Unsupported(NativeUnavailable.WasiWithoutTimeZones))
        assertEquals(unsupported, timeZoneOf("Europe/Vienna"))
        assertEquals(unsupported, timeZoneOf("Mars/Base"))
    }

    @Test
    fun `UTC and an offset name answer on WASI`() {
        assertTrue(timeZoneOf("UTC").isSuccess())
        assertTrue(timeZoneOf("+02:00").isSuccess())
    }

    @Test
    fun `a malformed offset name is unknown on WASI as elsewhere`() {
        listOf("", "+25:00", "-", "UTC+25", "GMT-99", "UT+", "UTC+x").forEach { name ->
            assertEquals(Err(TimeZoneError.Unknown(name)), timeZoneOf(name), name)
        }
    }
}
