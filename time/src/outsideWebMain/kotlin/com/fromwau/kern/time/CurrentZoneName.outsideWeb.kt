package com.fromwau.kern.time

import kotlinx.datetime.TimeZoneContext

internal actual fun currentZoneName(): String? = TimeZoneContext.System.currentTimeZoneId()
