@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.time

import com.fromwau.kern.result.getOrNull
import kotlinx.datetime.UtcOffset
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertEquals

private fun intl(): JsAny = js("globalThis.Intl")

private fun setIntl(intl: JsAny?): Unit = js("{ globalThis.Intl = intl === null ? undefined : intl; }")

private fun intlNaming(zone: String?): JsAny = js(
    """({ DateTimeFormat: function () {
        return { resolvedOptions: function () { return { timeZone: zone === null ? undefined : zone }; } };
    } })""",
)

private fun setDateMinutesBehindUtc(minutes: Double): Unit = js(
    """{
        globalThis.kernDateOffset = Date.prototype.getTimezoneOffset;
        Date.prototype.getTimezoneOffset = function () { return minutes; };
    }""",
)

private fun restoreDate(): Unit =
    js("{ Date.prototype.getTimezoneOffset = globalThis.kernDateOffset; delete globalThis.kernDateOffset; }")

class CurrentTimeZoneWebTest {
    /** The current zone where Intl is [intl] and Date runs [hoursAhead] of UTC. */
    private fun currentWith(
        intl: JsAny?,
        hoursAhead: Int,
    ): CurrentZone {
        val original = intl()
        setIntl(intl)
        setDateMinutesBehindUtc(-60.0 * hoursAhead)
        return try {
            currentTimeZone()
        } finally {
            restoreDate()
            setIntl(original)
        }
    }

    @Test
    fun `a region Intl names is known when Date runs at its offset`() {
        val tokyo = checkNotNull(timeZoneOf("Asia/Tokyo").getOrNull())

        assertEquals(CurrentZone.Known(tokyo), currentWith(intlNaming("Asia/Tokyo"), hoursAhead = 9))
    }

    @Test
    fun `the offset of Date wins over a region or an offset of Intl that contradicts it`() {
        listOf("Asia/Tokyo", "+03:00").forEach { name ->
            assertEquals(offsetOnly(UtcOffset(hours = -3)), currentWith(intlNaming(name), hoursAhead = -3), name)
        }
    }

    @Test
    fun `no name of Intl leaves the offset of Date`() {
        listOf(intlNaming(null), intlNaming("Etc/Unknown"), null).forEach { intl ->
            assertEquals(offsetOnly(UtcOffset(hours = -5)), currentWith(intl, hoursAhead = -5))
        }
    }

    @Test
    fun `a name of Intl the database lacks is kept`() {
        assertEquals(
            offsetOnly(UtcOffset(hours = -5), unknownName = "SystemV/EST5"),
            currentWith(intlNaming("SystemV/EST5"), hoursAhead = -5),
        )
    }
}
