# time

Time zones by name for Kotlin Multiplatform, as kotlinx-datetime's own `TimeZone`.

- `timeZoneOf(name)` finds a zone by its IANA name (`Europe/Vienna`), `UTC` or an offset (`+02:00`). It answers alike
  on every target, with a typed error for a name it does not know.
- `currentTimeZone()` is the zone the device or system is set to. That depends on the system, and it says so when the
  system does not name its zone.

**Targets:** JVM, Android, linuxX64, linuxArm64, mingwX64, macOS, iOS, tvOS, watchOS, and js, wasmJs and wasmWasi in
Node.js, a browser or a WASI runtime.

## Quick start

```kotlin
dependencies {
    implementation("com.fromwau.kern:time:$kernVersion")
}
```

```kotlin
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.time.timeZoneOf
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

fun main() {
    val vienna = timeZoneOf("Europe/Vienna").getOrNull() ?: return
    val noon = Instant.parse("2026-07-01T12:00:00Z")
    println(vienna.offsetAt(noon)) // +02:00
    println(noon.toLocalDateTime(vienna)) // 2026-07-01T14:00

    val meeting = LocalDateTime.parse("2026-07-01T14:00")
    println(meeting.toInstant(vienna, TransitionHandler.USE_OFFSET_BEFORE)) // 2026-07-01T12:00:00Z

    println(timeZoneOf("europe/vienna")) // Error(error=Unknown(name=europe/vienna))
}
```

Import `kotlin.time.Instant` and `kotlin.time.Clock` by name, as here: kotlinx-datetime has old types of the same names,
so the star imports `kotlin.time.*` and `kotlinx.datetime.*` clash.

## Add to your build

```kotlin
repositories {
    mavenCentral()
    maven("https://maven.frommhund.xyz/releases")
}

dependencies {
    implementation("com.fromwau.kern:time:$kernVersion")
}
```

- KMP consumers put it in `commonMain`.
- `timeZoneOf`, `TimeZoneError`, `currentTimeZone` and `CurrentZone` are in the package `com.fromwau.kern.time`.
  Everything you do with a zone is kotlinx-datetime's, which comes along with its zone table; you declare neither.
- Needs what [every kern module needs](../README.md#requirements).

## Why not kotlinx-datetime alone

kotlinx-datetime's `TimeZoneContext.System` asks each platform's own database: the JDK's, the device's, the system's
files or none at all. The same name may give other rules on the next host, and on JS and wasmJs every region name
fails unless the program loads a database of its own.

kotlinx-datetime also has the answer to that, the artifact `kotlinx-datetime-zoneinfo` with `TimeZoneContext.Bundled`:
one table for every target. `time` is a thin layer over it. If you already use it and are happy with `getOrNull`, you
gain only this:

- **An error that carries the name.** `getOrNull` answers `null`; `timeZoneOf` answers
  `TimeZoneError.Unknown("europe/vienna")`, which travels through your own `Result`s up to the message you show.
- **A current zone that does not throw or guess.** `TimeZoneContext.Bundled.currentTimeZone()` throws when the table
  lacks the zone the system names, and on wasmJs a system that names none ends the program. On native Linux it never
  reads the variable `TZ`, and it answers `UTC` in a container without tzdata whatever the link says.
  [`currentTimeZone()`](#the-current-zone) handles each of these.
- **The table at the right version.** It is built against kotlinx-datetime's internals, so the two versions must
  match. `time` brings a matching pair.

## Names

`timeZoneOf` reads an IANA zone name, `UTC`, or an offset.

- A name is matched in its IANA casing: `europe/vienna` and `utc` are `TimeZoneError.Unknown`, as is a name the table
  lacks and a name with a space around it. [Names people type](#names-people-type) shows how to accept any casing.
- An alias keeps the name you asked for: `US/Pacific` is the zone `US/Pacific`, with the rules of
  `America/Los_Angeles`.
- `EST` is -05:00 all year. For New York's time, which has summer time, use `America/New_York`.
- `PST`, `IST` and other three-letter names only the JDK and ICU know are `Unknown`.

Offsets, up to 18 hours either side:

| You write | You get |
|---|---|
| `+02:00`, `+0200`, `+02`, `+2` | `+02:00` |
| `UTC+2`, `GMT+2`, `UT+2`, with any offset form above | the prefix and the offset, such as `UTC+02:00` |
| `+02:30`, `+0230` | `+02:30` |
| `+02:30:15` | `+02:30:15`: an offset may carry seconds |
| `Z`, `z`, `+00:00` | `Z`: an offset of zero prints as `Z` |
| `+2:30`, `+5:30`, `+230` | `Unknown`: with minutes, the hour needs two digits |
| `utc+2`, `gmt+2` | `Unknown`: the prefix is in capitals |
| `−5`, with the Unicode minus | `Unknown`: the minus is the one on the keyboard, `-5` |
| `+19`, `+18:01` | `Unknown`: past 18 hours |

`GMT+5` and `Etc/GMT+5` are opposites. `GMT+5` is an offset, +05:00. `Etc/GMT+5` is an IANA name whose sign is
reversed, so it is -05:00.

### List the zones

```kotlin
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.zoneinfo.Bundled

val names = TimeZoneContext.Bundled.availableZoneIds().sorted()
println(names.size) // 597
println(names.first()) // Africa/Abidjan
```

The set comes in no order, so sort it for a menu. In IANA's release 2026f, 253 of the 597 names are aliases of another,
such as `Asia/Calcutta` of `Asia/Kolkata`, and the table does not say which names belong together. The count changes
with the table's version. Offsets such as `+02:00` are not in it, though `timeZoneOf` reads them.

### Names people type

No two names differ only in their casing, so a typed name can be matched without it. Offsets go to `timeZoneOf` as they
are:

```kotlin
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.time.TimeZoneError
import com.fromwau.kern.time.timeZoneOf
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.zoneinfo.Bundled

fun timeZoneTyped(text: String): Result<TimeZone, TimeZoneError.Unknown> {
    val typed = text.trim()
    val listed = TimeZoneContext.Bundled.availableZoneIds().firstOrNull { it.equals(typed, ignoreCase = true) }
    return timeZoneOf(listed ?: typed)
}

println(timeZoneTyped(" europe/vienna").getOrNull()?.id) // Europe/Vienna
println(timeZoneTyped("+2").getOrNull()?.id) // +02:00
```

To let people find a zone by a part of its name, compare only letters, digits and `/`, and put the cities that start
with the typed text first:

```kotlin
fun search(typed: String): List<String> {
    val wanted = searchable(typed)
    return TimeZoneContext.Bundled.availableZoneIds()
        .filter { '/' in it && !it.startsWith("Etc/") && wanted in searchable(it) }
        .sortedWith(compareBy({ !searchable(it.substringAfterLast('/')).startsWith(wanted) }, { it }))
}

fun searchable(text: String): String = text.lowercase().filter { it.isLetterOrDigit() || it == '/' }

println(search("port au prince")) // [America/Port-au-Prince]
println(search("st. johns")) // [America/St_Johns]
println(search("ist")) // [Asia/Istanbul, Europe/Istanbul, America/Boa_Vista, Indian/Christmas]
println(search("munich")) // []
```

- Show each result with its offset now, `zone.offsetAt(Clock.System.now())`. Someone who types `ist` for India's time
  then sees that Istanbul is not it: the search knows no abbreviations.
- A zone is named after one city for a whole region, so many real cities find nothing: Munich's time is
  `Europe/Berlin`. An app that lets people type any city needs a list of cities with their zones.
- The search leaves out names without a `/`, such as `EST` and `UTC`, and `Etc/`, whose signs are reversed. Offer `UTC`
  as an entry of its own.

## The current zone

To show times as the user's clock does, take `.zone`:

```kotlin
import com.fromwau.kern.time.currentTimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock

println(Clock.System.now().toLocalDateTime(currentTimeZone().zone))
```

`currentTimeZone()` never fails and never throws, as a system always has a local time. What can be missing is the zone
it belongs to. Look at the type before you save the zone or plan a date in another season with it:

```kotlin
import com.fromwau.kern.time.CurrentZone

fun settingLine(current: CurrentZone): String = when (current) {
    is CurrentZone.Known -> "Your time zone: ${current.zone.id}"
    is CurrentZone.OffsetOnly -> "Your time zone is not known. Times are shown at ${current.zone.offset}."
}
```

In tests, build the answer yourself: `CurrentZone.Known(zone)` or
`CurrentZone.OffsetOnly(FixedOffsetTimeZone(UtcOffset(hours = -8)), unknownName = "PST")`.

- `Known`: the system names its zone and the table has it. It is right for past and future dates.
- `OffsetOnly`: only the offset the system's clock runs at right now. It has no summer time, so a date in another
  season may come out an hour off. `unknownName` is the name the system gave which the table lacks, such as `PST`. It
  is null when the system gave no name, or one that does not fit its own clock. The JVM and Node.js hide most bad values
  of `TZ`, so it is often null there: use it for a message, not for logic.

A system at UTC is `Known(UTC)` or an `OffsetOnly` at offset zero, depending on the platform and the setting. So do not
take `OffsetOnly` for an error. `TZ=UTC` gives `Known(UTC)` on every platform that reads `TZ`. A JVM in a container
without any zone setting runs at `GMT` and gives `OffsetOnly`, as do `TZ=GMT` on the JVM and Node.js, and `TZ=""` on
Node.js.

What each platform reads:

- **Linux, native:** the variable `TZ` as the C library reads it, `TZDIR` included, then the link `/etc/localtime`, then
  `/etc/timezone` if `/etc/localtime` is a copied file. Without any of them it is `UTC`. A rule such as
  `TZ=EST5EDT,M3.2.0,M11.1.0` names no zone, so it gives `OffsetOnly`. So does a name whose file holds another zone: a
  container with the host's `/etc/localtime` mounted keeps the name of its image, such as `Etc/UTC`, while its clock
  runs at the host's zone. Older zone data on the system matters only if it gives a wrong offset right now, or if it
  differs from kern's table in the coming year and in each of the last five. The zone is then `OffsetOnly` too.
  A wrong name can go unnoticed only while both zones show the same time and shared their rules until a few years ago.
- **Apple, native:** `TZ` in the same way, then the device's setting.
- **Windows, native:** the system's setting. Windows has one zone for several countries, so a PC in Vienna answers
  `Europe/Berlin`. When the user switched off the automatic change to summer time, it is `OffsetOnly`.
- **JVM and Android:** the name of `java.util.TimeZone.getDefault()`, with the rules of kern's table. The
  zone is right on an outdated JDK too, where `java.time` in the same program can show another time. A default a
  program made up without the rules of its name, such as `SimpleTimeZone(3600000, "UTC")`, gives `OffsetOnly`. A
  desktop JVM reads the system's setting once, at its start.
- **Node.js and browsers:** the zone `Intl` names, if `Date` runs at that zone's offset now. If not, `Date` is right.
- **WASI:** always `UTC`, as WASI has no such setting.

Two cases can surprise you:

- **Linux without tzdata**, as in many container images. The C library then runs at UTC, `date` too, whatever zone is
  set. `currentTimeZone()` answers the zone that was set, `Known(Asia/Tokyo)`, as the rules come from its own table.
  The same goes for a single name the installed tzdata lacks, such as `US/Pacific` on Debian 13 without the package
  `tzdata-legacy`.
- **A `TZ` the JVM or Node.js reads in its own way.** For `TZ=GMT+3` the C library, native programs and Node.js run
  three hours behind UTC, and the JVM three hours ahead. `TZ=EST5EDT,M3.2.0,M11.1.0` has no summer time on the JVM,
  and Node.js ignores it for the system's zone. `currentTimeZone()` follows the clock its own program runs by.

A zone you hold does not follow a change of the setting. Call `currentTimeZone()` again to see it. A long-running Linux
program may keep the old clock where its C library caches the file, as with `TZ=:/etc/localtime`, and then gets
`OffsetOnly`. A call takes well under a millisecond on a desktop PC, so calling it on each redraw is fine, but not for
each row of a list.

## Save a zone

Save `zone.id` and look it up again with `timeZoneOf`. Do not save `toString()`, which adds where the zone came from.

Of the current zone, save only a `Known`. The id of an `OffsetOnly` would freeze today's offset for good:

```kotlin
val toSave = (currentTimeZone() as? CurrentZone.Known)?.zone?.id
```

An IANA name comes back as you wrote it, except `GMT+0` and `GMT-0`, which become `GMT`. An offset takes its full
form. Every `id` can be looked up again:

```kotlin
println(timeZoneOf("US/Pacific").getOrNull()?.id) // US/Pacific
println(timeZoneOf("+2").getOrNull()?.id) // +02:00
println(timeZoneOf("GMT+0").getOrNull()?.id) // GMT
println(timeZoneOf("+0").getOrNull()?.id) // Z
```

A table can lack a name another one has, for example when a newer version of your app saved it. When the lookup of a
saved name fails, keep the string and work with a fallback, so that the user's choice is there again after an update.

## Compare zones

Two zones from `timeZoneOf` are equal when their `id`s are:

```kotlin
println(timeZoneOf("+2") == timeZoneOf("+02:00")) // true
println(timeZoneOf("Asia/Calcutta") == timeZoneOf("Asia/Kolkata")) // false: one place, two names
println(timeZoneOf("UTC") == timeZoneOf("Etc/UTC")) // false
```

A region zone from `TimeZoneContext.System` need not equal the one of that name from `timeZoneOf`, as their rules come
from different databases. Compare the `id`s if only the name matters.

## Local times that are skipped or happen twice

When clocks go forward, some local times never happen; when they go back, some happen twice. `offsetInfoFor` tells you:

```kotlin
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalDateTimeOffsetInfo
import kotlinx.datetime.TimeZone

fun check(local: LocalDateTime, zone: TimeZone): String = when (val info = zone.offsetInfoFor(local)) {
    is LocalDateTimeOffsetInfo.Regular -> "once, at ${info.offset}"
    is LocalDateTimeOffsetInfo.Gap -> "never, clocks go from ${info.offsetBefore} to ${info.offsetAfter}"
    is LocalDateTimeOffsetInfo.Overlap -> "twice, at ${info.offsetBefore} and ${info.offsetAfter}"
}

println(check(LocalDateTime.parse("2026-07-01T14:00"), vienna)) // once, at +02:00
println(check(LocalDateTime.parse("2026-03-29T02:30"), vienna)) // never, clocks go from +01:00 to +02:00
println(check(LocalDateTime.parse("2026-10-25T02:30"), vienna)) // twice, at +02:00 and +01:00
```

`toInstant` takes a `TransitionHandler` that decides. `USE_OFFSET_BEFORE` always answers: in a gap it uses the offset
before it, and of two instants it takes the earlier. `toInstant(zone)` without a handler does the same, but
kotlinx-datetime has deprecated it.

```kotlin
val skipped = LocalDateTime.parse("2026-03-29T02:30").toInstant(vienna, TransitionHandler.USE_OFFSET_BEFORE)
println(skipped) // 2026-03-29T01:30:00Z
println(skipped.toLocalDateTime(vienna)) // 2026-03-29T03:30
```

The earlier instant can be the wrong one. On 2026-10-25 a flight leaves London at 01:45, just before the clocks go back,
and lands in Vienna at 02:30, just after. It takes 45 minutes, but `USE_OFFSET_BEFORE` makes it minus 15. An `Overlap`
has both instants, so take the one that fits:

```kotlin
val takeoff = Instant.parse("2026-10-25T00:45:00Z") // 01:45 in London
val landing = LocalDateTime.parse("2026-10-25T02:30")
val info = vienna.offsetInfoFor(landing)
if (info is LocalDateTimeOffsetInfo.Overlap) {
    println(landing.toInstant(info.offsetBefore) - takeoff) // -15m
    println(landing.toInstant(info.offsetAfter) - takeoff) // 45m
}
```

To refuse such times instead, pass `REJECT_TRANSITIONS`, which throws an `IllegalArgumentException` for both.

### The start of a day

A day does not always start at midnight, as clocks can skip it. `atStartOfDayIn` finds the first moment of the date:

```kotlin
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.time.timeZoneOf
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant

val toronto = timeZoneOf("America/Toronto").getOrNull() ?: return
val date = LocalDate(1919, 3, 31)
println(date.atStartOfDayIn(toronto)) // 1919-03-31T04:30:00Z
println(date.atTime(0, 0).toInstant(toronto, TransitionHandler.USE_OFFSET_BEFORE)) // 1919-03-31T05:00:00Z
```

### Every day at the same time

A loop that makes one instant for each date, as an alarm does, has two traps:

- **The same instant twice.** Samoa crossed the date line and had no 2011-12-30, so in `Pacific/Apia` noon of that day
  is noon of the 31st. Drop duplicates.
- **A time that lands on the next date.** 23:30 on 2026-03-28 is skipped in `America/Nuuk` and becomes
  2026-03-29T01:30Z, 00:30 on the 29th there. To find the next ring after a moment, start one day before its date.

### The next clock change

```kotlin
val next = vienna.transitionsAfter(Instant.parse("2026-07-01T12:00:00Z")).firstOrNull()
println(next?.transitionInstant) // 2026-10-25T01:00:00Z
println("${next?.offsetBefore} to ${next?.offsetAfter}") // +02:00 to +01:00
```

A zone without clock changes ahead, such as `UTC`, gives an empty sequence. One with summer time gives a sequence that
goes on for millions of years, so take what you need.

## Coming from java.time

| java.time | Here |
|---|---|
| `ZoneId.of(name)` | `timeZoneOf(name)` |
| `ZoneId.systemDefault()` | `currentTimeZone().zone` |
| `instant.atZone(zone).toLocalDateTime()` | `instant.toLocalDateTime(zone)` |
| `local.atZone(zone).toInstant()` | `local.toInstant(zone, TransitionHandler.USE_OFFSET_BEFORE)` |
| `zone.rules.getValidOffsets(local)` | `zone.offsetInfoFor(local)` |
| `zone.rules.nextTransition(instant)` | `zone.transitionsAfter(instant).firstOrNull()` |
| `date.atStartOfDay(zone).toInstant()` | `date.atStartOfDayIn(zone)` |
| `instant.atZone(zone).toOffsetDateTime()`, printed | `instant.format(ISO_DATE_TIME_OFFSET, zone.offsetAt(instant))` |

`ISO_DATE_TIME_OFFSET` is in `kotlinx.datetime.format.DateTimeComponents.Formats`, and prints
`2026-07-01T14:00:00+02:00`.

`zone.toJavaZoneId()` takes only the name along. The `ZoneId` has the JDK's rules, not those of this table, so an
outdated JDK can answer another time. It throws for `EST`, `MST`, `HST` and `ROC`, which `ZoneId.of` refuses. The other
way round, `ZoneId.of` accepts `SystemV/EST5` and its family, which IANA dropped.

## Limits

- **Instants about a billion years away throw.** `LocalDateTime` holds the years up to 999,999,999 either side of 0,
  and `Instant` a little more. For an instant in between, `toLocalDateTime` throws kotlinx-datetime's
  `DateTimeArithmeticException`. At the far future end, `offsetAt` and `transitionsAfter` throw it too in a zone
  with yearly clock changes. `Instant.fromEpochSeconds(Long.MAX_VALUE)` is such an instant;
  `Instant.DISTANT_FUTURE` is not. Check instants that come from untrusted numbers.
- **Each lookup reads the zone from the table again.** Look a zone up once and keep it, rather than once per row.
- **The table takes about 1 MB** in your program.
- **On WASI, adding `time` changes kotlinx-datetime's `TimeZoneContext.System`** for the whole program: it answers
  from this table too, where it would otherwise know no regions.

## Where the answers come from

The rules come from the IANA time zone database that
[`kotlinx-datetime-zoneinfo`](https://github.com/Kotlin/kotlinx-datetime#timezone-databases) bundles, never from the
system.

`time` brings in the release its version was built with. Its versions read `<IANA release>-spi.<kotlinx-datetime>`,
such as `2026f-spi.0.9.0`. To get newer tzdata without a new `time`, declare a newer one yourself, built for the
kotlinx-datetime your build resolves; Gradle takes the higher version:

```kotlin
dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-datetime-zoneinfo:$ianaRelease-spi.$kotlinxDatetimeVersion")
}
```

After upgrading kotlinx-datetime, declare the `kotlinx-datetime-zoneinfo` built for that version too. Gradle compares
the IANA release first, so an older table for a newer kotlinx-datetime loses to the one `time` brings.

## License

[Apache-2.0](../LICENSE).
