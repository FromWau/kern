@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.time

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js

// Not kotlinx-datetime's currentTimeZoneId(): Node leaves the name undefined under TZ=EST5, which it returns as a
// String, and on wasmJs the first use of that String is a trap no catch can hold.
internal actual fun currentZoneName(): String? = intlZoneName()

private fun intlZoneName(): String? =
    js("(typeof Intl === 'undefined' ? null : (Intl.DateTimeFormat().resolvedOptions().timeZone || null))")
