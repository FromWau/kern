package com.fromwau.kern.time

import kotlinx.datetime.TimeZone
import kotlin.time.Instant

internal actual fun systemTimeZone(now: Instant): CurrentZone = CurrentZone.Known(TimeZone.UTC)
