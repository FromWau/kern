@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import kotlinx.datetime.IllegalTimeZoneException
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.UtcOffset
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Instant

/** The local offset from UTC at an instant, which a text line is stamped with. */
internal fun interface LocalClock {
    fun offsetAt(instant: Instant): UtcOffset
}

/** The system's local clock as it is now; each text-rendering sink reads it once, on its first entry. */
internal expect fun systemLocalClock(): LocalClock

// Android has no offset for the last years an Instant can hold and throws, so those get that of the nearest it knows.
internal fun TimeZone.asLocalClock(): LocalClock = LocalClock { instant ->
    val known = instant.coerceIn(Instant.DISTANT_PAST, Instant.DISTANT_FUTURE)
    try {
        offsetAt(instant)
    } catch (e: Throwable) {
        if (known == instant || !e.isPlatformZoneFailure()) throw e
        offsetAt(known)
    }
}

/**
 * The zone kotlinx-datetime reports for the system, or UTC, with one note per process on standard error, when this
 * platform cannot read the system's zone.
 */
internal fun kotlinxSystemClock(
    systemZone: () -> TimeZone = TimeZoneContext.System::currentTimeZone,
    fallbackNote: OnceNote = zoneFallbackNote,
): LocalClock {
    val zone = try {
        systemZone()
    } catch (e: Throwable) {
        if (!e.isUnreadableSystemZone()) throw e
        fallbackNote.write("text lines are stamped in UTC: the system time zone could not be read: $e", e)
        TimeZone.UTC
    }
    return zone.asLocalClock()
}

/**
 * Whether this is how the platform says it cannot read the system's zone: [IllegalTimeZoneException] everywhere, plus
 * what the platform's own zone lookup throws.
 */
internal fun Throwable.isUnreadableSystemZone(): Boolean = this is IllegalTimeZoneException || isPlatformZoneFailure()

/** Whether this is what the platform's own zone lookup throws when it cannot read the system's zone. */
internal expect fun Throwable.isPlatformZoneFailure(): Boolean

private val zoneFallbackNote = OnceNote(::reportUnreadableZone)

/** Writes its first message through [report] and drops every later one. */
internal class OnceNote(private val report: (message: String, thrown: Throwable) -> Unit) {
    private val written = AtomicBoolean(false)

    fun write(message: String, thrown: Throwable) {
        if (written.compareAndSet(expectedValue = false, newValue = true)) report(message, thrown)
    }
}
