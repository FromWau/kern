package com.fromwau.kern.time

import com.fromwau.kern.result.getOrNull
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.zoneinfo.Bundled
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Where a POSIX system keeps its time zone setting, and the clock its C library makes of it. */
internal interface PosixZoneSettings {
    /** The variable `TZ`, or null when it is not set. */
    val tz: String?

    /** The text of the symlink at [path], or null when none is there. */
    fun linkTarget(path: String): String?

    /** Whether a file is at [path], or at the end of the links there. */
    fun exists(path: String): Boolean

    /** The text of the small file at [path], or null when it cannot be read. */
    fun text(path: String): String?

    fun offsetAt(instant: Instant): UtcOffset
}

internal const val LOCALTIME = "/etc/localtime"
internal const val TIMEZONE = "/etc/timezone"

/**
 * The zone [tz] sets as the C library reads it: a zone's name, a path to its file, each with or without a leading
 * colon, a rule such as `EST5EDT,M3.2.0,M11.1.0`, or nothing for UTC. A name counts as [zoneOfFile] says.
 */
internal fun PosixZoneSettings.zoneOfVariable(
    tz: String,
    now: Instant,
): CurrentZone {
    val value = tz.removePrefix(":")
    if (value.isEmpty() || value.matches(utcRule)) return CurrentZone.Known(TimeZone.UTC)
    if (value.startsWith("/")) return zoneOfFile(value, now)
    // Not timeZoneOf, which reads GMT+3 as three hours ahead of UTC where the C library reads three behind.
    databaseZone(value)?.let { return knownUnlessClockDiffers(it, file = "$DATABASE$value", now) }
    return offsetOnly(offsetAt(now), unknownName = value.takeUnless { it.contains(rule) })
}

/**
 * The zone of the file at [path] by its name in the time zone database's folder, or by that of a link on the way to it.
 * A file that is missing, as without tzdata, counts by its name; one that exists has to hold that zone.
 */
internal fun PosixZoneSettings.zoneOfFile(
    path: String,
    now: Instant,
): CurrentZone {
    val files = links(path).toList()
    val names = files.mapNotNull(::nameInDatabaseFolder)
    names.firstNotNullOfOrNull(::databaseZone)?.let { return knownUnlessClockDiffers(it, path, now) }
    return when {
        names.isNotEmpty() -> offsetOnly(offsetAt(now), unknownName = names.first())
        path != LOCALTIME -> offsetOnly(offsetAt(now))
        files.size == 1 && !exists(path) -> CurrentZone.Known(TimeZone.UTC)
        else -> zoneOfCopiedFile(now)
    }
}

/** The zone whose file was copied to [LOCALTIME]: the one [TIMEZONE] names, if the clock follows its rules. */
private fun PosixZoneSettings.zoneOfCopiedFile(now: Instant): CurrentZone {
    val name = text(TIMEZONE).orEmpty()
        .lineSequence()
        .map(String::trim)
        .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
        ?: return offsetOnly(offsetAt(now))
    val zone = databaseZone(name) ?: return offsetOnly(offsetAt(now), unknownName = name)
    return knownUnlessClockDiffers(zone, LOCALTIME, now)
}

/**
 * [zone], unless [file] exists and the clock the C library makes of it runs by other rules: a container may have the
 * host's file mounted over the one its own link names.
 */
private fun PosixZoneSettings.knownUnlessClockDiffers(
    zone: TimeZone,
    file: String,
    now: Instant,
): CurrentZone = if (exists(file) && !clockFollows(zone, now)) offsetOnly(offsetAt(now)) else CurrentZone.Known(zone)

/**
 * Whether the clock has the offsets of [zone] for a year from [now]: every two weeks, as Morocco's change for Ramadan
 * lasts about a month, and around each change of [zone], as Athens and Jerusalem change only days apart.
 */
private fun PosixZoneSettings.clockFollows(
    zone: TimeZone,
    now: Instant,
): Boolean {
    val end = now + 366.days
    val fortnights = generateSequence(now) { it + 14.days }.takeWhile { it <= end }
    val changes = zone.transitionsAfter(now)
        .map { it.transitionInstant }
        .takeWhile { it <= end }
        .flatMap { sequenceOf(it - 1.seconds, it) }
    return (fortnights + changes).all { zone.offsetAt(it) == offsetAt(it) }
}

/** [path] and where each link from there on points, stopping where the kernel gives up on a loop. */
private fun PosixZoneSettings.links(path: String): Sequence<String> = generateSequence(path) { link ->
    val target = linkTarget(link)
    if (target == null || target.startsWith("/")) target else "${link.substringBeforeLast('/')}/$target"
}.take(MAX_LINKS)

private const val MAX_LINKS = 40

private const val DATABASE = "/usr/share/zoneinfo/"

private fun nameInDatabaseFolder(path: String): String? = path
    .replace(slashes, "/")
    .substringAfterLast("/zoneinfo/", missingDelimiterValue = "")
    .ifEmpty { null }

private val slashes = Regex("/+")

// A system's database holds each zone again under posix/ and, with leap seconds, right/.
private fun databaseZone(name: String): TimeZone? {
    val zone = name.removePrefix("posix/").removePrefix("right/")
    return if (zone in TimeZoneContext.Bundled.availableZoneIds()) timeZoneOf(zone).getOrNull() else null
}

/** A POSIX rule's start: an abbreviation, in angle brackets or of letters, and the hours behind UTC. */
private val rule = Regex("^(<[^>]+>|[A-Za-z]{3,})[+-]?[0-9]")

private val utcRule = Regex("UTC[+-]?0")
