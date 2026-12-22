# time

Time zones by name for Kotlin Multiplatform: kotlinx-datetime's own `TimeZone`, found alike on every target, with a
typed error instead of an exception.

- `timeZoneOf(name)` finds a zone by its IANA name (`Europe/Vienna`), `UTC` or an offset (`+02:00`).
- `currentTimeZone()` is the zone the device or system is set to.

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
- `timeZoneOf`, `currentTimeZone` and `TimeZoneError` are in the package `com.fromwau.kern.time`. Everything you do
  with a zone is kotlinx-datetime's, which comes along with its zone table; you declare neither.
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
- **The current zone without an exception.** `TimeZoneContext.Bundled.currentTimeZone()` throws when the table lacks
  the zone the system names, and on wasmJs an unnamed one ends the program. `currentTimeZone()` returns both as errors.
- **The table at the right version.** It is built against kotlinx-datetime's internals, so the two versions must
  match. `time` brings a matching pair.

## Names

`timeZoneOf` reads an IANA zone name, `UTC`, or an offset.

- A name is matched in its IANA casing: `europe/vienna` and `utc` are `TimeZoneError.Unknown`, as is a name the table
  lacks and a name with a space around it.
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
| `+2:30`, `+230` | `Unknown`: with minutes, the hour needs two digits |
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

The set comes in no order, so sort it for a menu. It holds aliases next to the names they stand for, such as both
`Asia/Calcutta` and `Asia/Kolkata`. The count changes with the table's version. Offsets such as `+02:00` are not in
it, though `timeZoneOf` reads them.

### Suggest the name someone meant

With kern's [`fuzzy`](../fuzzy/README.md) module added to your build:

```kotlin
import com.fromwau.kern.fuzzy.didYouMean
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.time.timeZoneOf
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.zoneinfo.Bundled

fun describe(typed: String): String = when (val found = timeZoneOf(typed)) {
    is Ok -> "using ${found.value.id}"
    is Err -> {
        val hint = didYouMean(typed, TimeZoneContext.Bundled.availableZoneIds().sorted())
        if (hint == null) "no time zone '$typed'" else "no time zone '$typed', did you mean '$hint'?"
    }
}

println(describe("europe/vienna")) // no time zone 'europe/vienna', did you mean 'Europe/Vienna'?
println(describe("Europe/Viena")) // no time zone 'Europe/Viena', did you mean 'Europe/Vienna'?
println(describe("Mars/Base")) // no time zone 'Mars/Base'
```

## The current zone

```kotlin
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.time.currentTimeZone
import kotlinx.datetime.TimeZone

val zone = currentTimeZone().getOrElse { TimeZone.UTC }
```

The system says which zone it is set to, and the rules come from the table. There are two ways to get no zone:

- `TimeZoneError.Unknown(name)`: the table lacks the zone the system names, such as `PST` from a JVM started with
  `-Duser.timezone=PST`.
- `TimeZoneError.CurrentUnnamed`: the system names no zone. On Linux `/etc/localtime` can be a file that belongs to no
  known zone, on Windows the setting can have no IANA name, and Node.js names none for `TZ=EST5`.

What each platform reads:

- **JVM and Android:** `java.util.TimeZone.getDefault()`. A desktop JVM reads the system's setting once, at its start.
- **Linux, native:** the link `/etc/localtime`, not the variable `TZ`. Without the link, or when its target is
  missing as in a container image without tzdata, the answer is `UTC`.
- **Windows, native:** the system's setting. Windows has one zone for several countries, so a PC in Vienna answers
  `Europe/Berlin`. The zone keeps its summer time even when the user switched off the automatic adjustment for it.
- **Node.js and browsers:** the zone `Intl` names.
- **WASI:** always `UTC`, as WASI has no such setting.

A zone you hold does not follow a change of the setting. Call `currentTimeZone()` again to see it.

## Save a zone

Save `zone.id` and look it up again with `timeZoneOf`. Do not save `toString()`, which adds where the zone came from.

```kotlin
println(timeZoneOf("US/Pacific").getOrNull()?.id) // US/Pacific
println(timeZoneOf("+2").getOrNull()?.id) // +02:00
println(timeZoneOf("GMT+0").getOrNull()?.id) // GMT
println(timeZoneOf("+0").getOrNull()?.id) // Z
println(timeZoneOf("-00:00").getOrNull()?.id) // Z
```

An IANA name comes back as you wrote it; only an offset takes its full form. Every `id` can be looked up again.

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
val twice = LocalDateTime.parse("2026-10-25T02:30").toInstant(vienna, TransitionHandler.USE_OFFSET_BEFORE)
println(twice) // 2026-10-25T00:30:00Z
```

### The start of a day

A day does not always start at midnight, as clocks can skip it. `atStartOfDayIn` finds the first moment of the date:

```kotlin
val toronto = timeZoneOf("America/Toronto").getOrNull() ?: return
val date = LocalDate(1919, 3, 31)
println(date.atStartOfDayIn(toronto)) // 1919-03-31T04:30:00Z
println(date.atTime(0, 0).toInstant(toronto, TransitionHandler.USE_OFFSET_BEFORE)) // 1919-03-31T05:00:00Z
```

### The next clock change

```kotlin
val next = vienna.transitionsAfter(Instant.parse("2026-07-01T12:00:00Z")).firstOrNull()
println(next?.transitionInstant) // 2026-10-25T01:00:00Z
println("${next?.offsetBefore} to ${next?.offsetAfter}") // +02:00 to +01:00
```

A zone without clock changes ahead, such as `UTC`, gives an empty sequence. One with summer time gives a sequence that
goes on for millions of years, so take what you need.

## Limits

- **Instants about a billion years away throw.** `LocalDateTime` holds the years up to 999,999,999 either side of 0,
  and `Instant` a little more. For an instant in between, `toLocalDateTime` throws kotlinx-datetime's
  `DateTimeArithmeticException`. In a zone with yearly clock changes, `offsetAt` and `transitionsAfter` throw it too.
  `Instant.fromEpochSeconds(Long.MAX_VALUE)` is such an instant; `Instant.DISTANT_FUTURE` is not. Check instants that
  come from untrusted numbers.
- **Each lookup reads the zone from the table again.** Look a zone up once and keep it, rather than once per row.
- **The table takes about 1 MB** in your program.
- **On WASI, adding `time` changes kotlinx-datetime's `TimeZoneContext.System`** for the whole program: it answers
  from this table too, where it would otherwise know no regions.

## Where the answers come from

Every target answers from the IANA time zone database that
[`kotlinx-datetime-zoneinfo`](https://github.com/Kotlin/kotlinx-datetime#timezone-databases) bundles. The rules do not
depend on the system, so a JVM, an Android device, Linux, Windows, a browser and a WASI runtime all agree.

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
