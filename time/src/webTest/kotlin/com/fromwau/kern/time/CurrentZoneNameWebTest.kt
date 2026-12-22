@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.time

import com.fromwau.kern.result.Err
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertEquals

private fun intl(): JsAny = js("globalThis.Intl")

private fun replaceIntl(intl: JsAny?): Unit = js("{ globalThis.Intl = intl === null ? undefined : intl; }")

// As Node answers under TZ=EST5.
private fun intlNamingNoZone(): JsAny = js(
    """({ DateTimeFormat: function () {
        return { resolvedOptions: function () { return { timeZone: undefined }; } };
    } })""",
)

class CurrentZoneNameWebTest {
    private fun <T> withIntl(
        replacement: JsAny?,
        block: () -> T,
    ): T {
        val original = intl()
        replaceIntl(replacement)
        return try {
            block()
        } finally {
            replaceIntl(original)
        }
    }

    @Test
    fun `an undefined zone name of Intl is an unnamed current zone`() {
        assertEquals(Err(TimeZoneError.CurrentUnnamed), withIntl(intlNamingNoZone()) { currentTimeZone() })
    }

    @Test
    fun `a runtime without Intl has an unnamed current zone`() {
        assertEquals(Err(TimeZoneError.CurrentUnnamed), withIntl(null) { currentTimeZone() })
    }
}
