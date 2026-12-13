# time

A time zone by name that answers alike on every Kotlin Multiplatform target, for IANA's zone names.

kotlinx-datetime's `TimeZone.of("Europe/Vienna")` answers on the JVM and native targets, but throws on JS, wasmJs and
wasmWasi unless the program bundles a time zone database. `timeZoneOf` finds the zone on every target from the host's
own database, and answers in kotlinx-datetime's types.

**Targets:** JVM, Android, linuxX64, mingwX64, js and wasmJs in Node.js or a browser, and wasmWasi. Under WASI only
`UTC` and offsets are found; a region zone is `Unsupported`.

## Quick start

```kotlin
dependencies {
    implementation("com.fromwau.kern:time:$kernVersion")
}
```

```kotlin
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.time.timeZoneOf
import com.fromwau.kern.time.toInstant
import com.fromwau.kern.time.toLocalDateTime
import kotlinx.datetime.LocalDateTime
import kotlin.time.Instant

fun main() {
    val vienna = timeZoneOf("Europe/Vienna").getOrNull() ?: return
    val noon = Instant.parse("2026-07-01T12:00:00Z")
    println(vienna.offsetAt(noon).getOrNull()) // +02:00
    println(noon.toLocalDateTime(vienna).getOrNull()) // 2026-07-01T14:00
    println(LocalDateTime.parse("2026-03-29T02:30").toInstant(vienna).getOrNull()) // 2026-03-29T01:30:00Z: summer time skips 02:30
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
- `timeZoneOf`, `Zone`, `TimeZoneError` and `ZoneLookupError` are in the package `com.fromwau.kern.time`.
- Needs what [every kern module needs](../README.md#requirements).

## Names

`timeZoneOf` reads an IANA zone name (`Europe/Vienna`), `UTC`, or an offset (`+02:00`, `+2`, `UTC+2`), as
kotlinx-datetime's `TimeZone.of` reads them.

- A name is matched in its IANA casing on every target: `europe/vienna` is `TimeZoneError.Unknown`, as is a name the
  database lacks, a path such as `../../etc/passwd`, an offset past 18 hours, and `SYSTEM`.
- A link keeps the name it was asked for: `US/Pacific` is the zone `US/Pacific`, with the rules of
  `America/Los_Angeles`.
- The three-letter names that ICU and the JDK add beside IANA's, such as `PST`, `IST` and `AET`, IANA's placeholder
  `Factory`, and the links IANA dropped that a host still holds (`SystemV/EST5` and its family, `US/Pacific-New`,
  `Canada/East-Saskatchewan`), are `Unknown` on every target.
- One name still differs: the JDK lacks IANA's `EST`, `HST`, `MST` and `ROC`, which every other host finds. Not checked
  on Android, a browser or macOS.
- On JS and wasmJs, `Intl` resolves a link in another casing, such as `us/pacific`, to its zone of another name, so
  there it is found; elsewhere it is unknown.
- On a Windows without `icu.dll` a region name is `Unsupported(NativeUnavailable.NoWindowsIcu)`.
- Under WASI a region name is `TimeZoneError.Unsupported(NativeUnavailable.WasiWithoutTimeZones)`. A JavaScript
  runtime whose `Intl` cannot name an offset, such as a Node.js built without ICU, answers
  `Unsupported(NativeUnavailable.NoIntlOffsets)`.

## Where the answers come from

Each target asks its own host, as POSIX programs and Go do, so nothing is bundled:

| target | database |
|---|---|
| JVM, Android | the JDK's or the device's tzdb, through kotlinx-datetime |
| linuxX64, Apple, Android native | the system's TZif files, such as `/usr/share/zoneinfo`, through kotlinx-datetime |
| Windows (mingwX64) | the ICU of Windows, `icu.dll`, which Windows 10 version 1903 and newer carry |
| js, wasmJs | `Intl.DateTimeFormat`, from the ICU of Node.js or the browser |

On JS and wasmJs `Intl` must write offsets with `timeZoneName: 'longOffset'`, which Node.js has since 17.0.0 (V8 9.5)
and Chrome since 95. Older runtimes and a Node.js built without ICU answer `Unsupported(NoIntlOffsets)`.

The hosts update their databases on their own schedules, so two of them may hold different versions and answer
differently for a zone whose rules changed lately.

## A zone's answers

Each answer is a `Result<_, ZoneLookupError>`, as kern never throws. `ZoneLookupError.Unsupported` is a host that
found the zone and then gave no offset at an instant, which only JS, wasmJs and Windows can meet; the JVM, Android and
the other native targets always answer.

- `offsetAt(instant)`: the offset from UTC at that instant.
- `instant.toLocalDateTime(zone)`: the date and time a clock in the zone shows, `ZoneLookupError.OutOfRange` only
  within a year of `Instant`'s own limits.
- `dateTime.toInstant(zone)`: the instant a clock in the zone shows that date and time. In a gap, such as the hour
  skipped when summer time starts, the offset before the gap applies, so `02:30` becomes `03:30`; in an overlap the
  earlier instant wins. kotlinx-datetime answers the same.
- An instant past the range a target holds has the offset at that range's edge: on the JVM, Android and native targets
  but Windows, the years `LocalDateTime` holds, about 1e9 either side of 1970, and on JS, wasmJs and Windows, `Date`'s
  range, more than 8.64e15 ms from 1970.

## License

[Apache-2.0](../LICENSE).
