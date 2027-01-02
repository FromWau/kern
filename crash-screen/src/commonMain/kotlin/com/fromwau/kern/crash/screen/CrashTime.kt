package com.fromwau.kern.crash.screen

import com.fromwau.kern.logger.timeRenderer
import kotlin.time.Clock
import kotlin.time.Instant

/** The local time with its offset, as the log lines of a report start with it. The zone is looked up once a process. */
internal val localTime: (Instant) -> String = timeRenderer()

/** As long as any [localTime], whose length depends on the zone. A limit counted with this holds in every zone. */
internal val longestTime: (Instant) -> String = { "+1000000000-12-31T23:59:59.999+18:00:00" }

/** The time now, or null where it cannot be read, as with no memory left. */
internal fun nowOrNull(clock: Clock = Clock.System): Instant? = readOr({ null }) { clock.now() }

/** When the app crashed as [timeText] renders it, or null where that is not known or [timeText] throws. */
internal fun CrashReport.timeOrNull(timeText: (Instant) -> String): String? =
    crashedAt?.let { readOr({ null }) { timeText(it) } }

/** When the app crashed as text for [instantOrNull], or null where that is not known or there is no memory for it. */
internal fun CrashReport.portableTimeOrNull(): String? = timeOrNull { it.toString() }

/** The time [portableTimeOrNull] made this text of, or null where it is none. */
internal fun String.instantOrNull(): Instant? = Instant.parseOrNull(this)
