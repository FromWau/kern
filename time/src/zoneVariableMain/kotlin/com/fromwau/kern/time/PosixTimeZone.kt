package com.fromwau.kern.time

import com.fromwau.kern.result.getOrNull
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.zoneinfo.Bundled
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** Where a POSIX system keeps its time zone setting, and the clock its C library makes of it. */
internal interface PosixZoneSettings {
    /** The variable `TZ`, or null when it is not set. */
    val tz: String?

    /** The variable `TZDIR`, the folder the C library reads zones from instead of its own, or null when not set. */
    val tzdir: String?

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
    val value = tz.removePrefix(":").replace(slashes, "/")
    if (value.isEmpty() || value.matches(utcRule)) return CurrentZone.Known(TimeZone.UTC)
    if (value.startsWith("/")) return zoneOfFile(value, now)
    // Not timeZoneOf, which reads GMT+3 as three hours ahead of UTC where the C library reads three behind.
    databaseZone(value)?.let { return knownUnlessClockDiffers(it, file = "$databaseFolder$value", now) }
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
    val names = files.mapNotNull { nameInDatabaseFolder(it) }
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
 * Whether the clock has the offset of [zone] at [now] and all through the coming year or one of the last five calendar
 * years. A past year will do because a system with older data than the table has a recent change of rules wrong.
 */
private fun PosixZoneSettings.clockFollows(
    zone: TimeZone,
    now: Instant,
): Boolean {
    if (offsetAt(now) != zone.offsetAt(now)) return false
    val thisYear = now.toLocalDateTime(TimeZone.UTC).year
    val pastYears = (1..PAST_YEARS).asSequence().map { startOfYear(thisYear - it)..startOfYear(thisYear - it + 1) }
    return (sequenceOf(now..now + 366.days) + pastYears).any { clockFollows(zone, it) }
}

private const val PAST_YEARS = 5

private fun startOfYear(year: Int): Instant = LocalDate(year, 1, 1).atStartOfDayIn(TimeZone.UTC)

/**
 * Whether the clock has the offsets of [zone] all through [span]: every two weeks, to catch a change only the clock
 * makes, and around each change of [zone], as Athens and Jerusalem change only days apart.
 */
private fun PosixZoneSettings.clockFollows(
    zone: TimeZone,
    span: ClosedRange<Instant>,
): Boolean {
    val fortnights = generateSequence(span.start) { it + 14.days }.takeWhile { it <= span.endInclusive }
    // A minute off, as the clock of a zone under right/ counts leap seconds and changes 27 seconds apart.
    val changes = zone.transitionsAfter(span.start)
        .map { it.transitionInstant }
        .takeWhile { it <= span.endInclusive }
        .flatMap { sequenceOf(it - 1.minutes, it + 1.minutes) }
    return (fortnights + changes).all { zone.offsetAt(it) == offsetAt(it) }
}

/** [path] and where each link from there on points, stopping where the kernel gives up on a loop. */
private fun PosixZoneSettings.links(path: String): Sequence<String> = generateSequence(path) { link ->
    val target = linkTarget(link)
    if (target == null || target.startsWith("/")) target else "${link.substringBeforeLast('/')}/$target"
}.take(MAX_LINKS)

private const val MAX_LINKS = 40

/** The folder the C library looks a name in `TZ` up in, with a slash at its end. */
private val PosixZoneSettings.databaseFolder: String
    get() = "${tzdir.orEmpty().ifEmpty { "/usr/share/zoneinfo" }}/".replace(slashes, "/")

private fun PosixZoneSettings.nameInDatabaseFolder(path: String): String? {
    val file = path.replace(slashes, "/")
    val name = if (file.startsWith(databaseFolder)) {
        file.removePrefix(databaseFolder)
    } else {
        file.substringAfterLast("/zoneinfo/", missingDelimiterValue = "")
    }
    return name.ifEmpty { null }
}

private val slashes = Regex("/+")

// A system's database holds each zone again under posix/ and, with leap seconds, right/.
private fun databaseZone(name: String): TimeZone? {
    val zone = name.removePrefix("posix/").removePrefix("right/")
    return if (zone in TimeZoneContext.Bundled.availableZoneIds()) timeZoneOf(zone).getOrNull() else null
}

/** A POSIX rule's start: an abbreviation, in angle brackets or of letters, and the hours behind UTC. */
private val rule = Regex("^(<[^>]+>|[A-Za-z]{3,})[+-]?[0-9]")

private val utcRule = Regex("UTC[+-]?00?(:00){0,2}")
