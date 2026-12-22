package com.fromwau.kern.time

import com.fromwau.kern.result.getOrNull
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.zoneinfo.Bundled
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** Where a POSIX system keeps its time zone setting, and the clock its C library makes of it. */
internal interface PosixZoneSettings {
    /** The variable `TZ`, or null when it is not set. */
    val tz: String?

    /** The text of the symlink at [path], or null when none is there. */
    fun linkTarget(path: String): String?

    /** Whether a file is at [path], or at the end of the links there. */
    fun exists(path: String): Boolean

    /** The first line of the file at [path], or null when it cannot be read. */
    fun firstLine(path: String): String?

    fun offsetAt(instant: Instant): UtcOffset
}

internal const val LOCALTIME = "/etc/localtime"
internal const val TIMEZONE = "/etc/timezone"

/**
 * The zone [tz] sets as the C library reads it: a zone's name, a path to its file, each with or without a leading
 * colon, a rule such as `EST5EDT,M3.2.0,M11.1.0`, or nothing for UTC.
 */
internal fun PosixZoneSettings.zoneOfVariable(
    tz: String,
    now: Instant,
): CurrentZone {
    val value = tz.removePrefix(":")
    if (value.isEmpty()) return CurrentZone.Known(TimeZone.UTC)
    if (value.startsWith("/")) return zoneOfFile(value, now)
    // Not timeZoneOf, which reads GMT+3 as three hours ahead of UTC where the C library reads three behind.
    databaseZone(value)?.let { return CurrentZone.Known(it) }
    return offsetOnly(offsetAt(now), unknownName = value.takeUnless { it.contains(rule) })
}

/**
 * The zone of the file at [path] by its name in the time zone database's folder, or by that of a link on the way to it,
 * whether or not the file exists.
 */
internal fun PosixZoneSettings.zoneOfFile(
    path: String,
    now: Instant,
): CurrentZone {
    val files = links(path).toList()
    val names = files.mapNotNull(::nameInDatabaseFolder)
    names.firstNotNullOfOrNull(::databaseZone)?.let { return CurrentZone.Known(it) }
    return when {
        names.isNotEmpty() -> offsetOnly(offsetAt(now), unknownName = names.first())
        path != LOCALTIME -> offsetOnly(offsetAt(now))
        files.size == 1 && !exists(path) -> CurrentZone.Known(TimeZone.UTC)
        else -> zoneOfCopiedFile(now)
    }
}

/** The zone whose file was copied to [LOCALTIME]: the one [TIMEZONE] names, if the clock follows its rules. */
private fun PosixZoneSettings.zoneOfCopiedFile(now: Instant): CurrentZone {
    val name = firstLine(TIMEZONE)?.trim().orEmpty()
    if (name.isEmpty()) return offsetOnly(offsetAt(now))
    val zone = databaseZone(name) ?: return offsetOnly(offsetAt(now), unknownName = name)
    // Half a year on too: a winter of Europe/London has the offset of UTC.
    val followsRules = listOf(now, now + 182.days).all { zone.offsetAt(it) == offsetAt(it) }
    return if (followsRules) CurrentZone.Known(zone) else offsetOnly(offsetAt(now))
}

/** [path] and where each link from there on points, stopping where the kernel gives up on a loop. */
private fun PosixZoneSettings.links(path: String): Sequence<String> = generateSequence(path) { link ->
    val target = linkTarget(link)
    if (target == null || target.startsWith("/")) target else "${link.substringBeforeLast('/')}/$target"
}.take(MAX_LINKS)

private const val MAX_LINKS = 40

private fun nameInDatabaseFolder(path: String): String? =
    path.substringAfterLast("/zoneinfo/", missingDelimiterValue = "").ifEmpty { null }

// A system's database holds each zone again under posix/ and, with leap seconds, right/.
private fun databaseZone(name: String): TimeZone? {
    val zone = name.removePrefix("posix/").removePrefix("right/")
    return if (zone in TimeZoneContext.Bundled.availableZoneIds()) timeZoneOf(zone).getOrNull() else null
}

/** A POSIX rule's start: an abbreviation, in angle brackets or of letters, and the hours behind UTC. */
private val rule = Regex("^(<[^>]+>|[A-Za-z]{3,})[+-]?[0-9]")
