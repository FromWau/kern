# time

A time zone by name that answers alike on every Kotlin Multiplatform target, for IANA's zone names.

kotlinx-datetime's `TimeZone.of("Europe/Vienna")` asks each platform's own database: the JDK's, the device's, the
system's TZif files or none at all. The same call may answer differently from one host to the next, and it throws on
JS, wasmJs and WASI unless the program bundles a database. `timeZoneOf` finds the zone in one IANA table on every
target and answers in kotlinx-datetime's types.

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
import com.fromwau.kern.time.toInstant
import com.fromwau.kern.time.toLocalDateTime
import kotlinx.datetime.LocalDateTime
import kotlin.time.Instant

fun main() {
    val vienna = timeZoneOf("Europe/Vienna").getOrNull() ?: return
    val noon = Instant.parse("2026-07-01T12:00:00Z")
    println(vienna.offsetAt(noon)) // +02:00
    println(noon.toLocalDateTime(vienna).getOrNull()) // 2026-07-01T14:00
    println(LocalDateTime.parse("2026-03-29T02:30").toInstant(vienna)) // 2026-03-29T01:30:00Z: summer time skips 02:30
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

- A name is matched in its IANA casing: `europe/vienna` is `TimeZoneError.Unknown`, as is a name the database lacks,
  a path such as `../../etc/passwd`, an offset past 18 hours, and `SYSTEM`.
- A link keeps the name it was asked for: `US/Pacific` is the zone `US/Pacific`, with the rules of
  `America/Los_Angeles`.
- IANA's own `EST`, `HST`, `MST` and `ROC` are found. The three-letter names the JDK and ICU add beside IANA's, such
  as `PST`, `IST` and `AET`, IANA's placeholder `Factory`, and the links IANA dropped (`SystemV/EST5` and its family,
  `US/Pacific-New`, `Canada/East-Saskatchewan`) are `Unknown`.

## Where the answers come from

Every target answers from the IANA time zone database that
[`kotlinx-datetime-zoneinfo`](https://github.com/Kotlin/kotlinx-datetime#timezone-databases) bundles, through its
`TimeZoneContext.Bundled`. The table does not depend on the system: a JVM, an Android device, Linux, Windows, a
browser and a WASI runtime all answer with the same zones and the same rules.

`time` brings in the release its version was built with. Its versions read `<IANA release>-spi.<kotlinx-datetime>`,
such as `2026f-spi.0.9.0`. To get newer tzdata without a new `time`, declare a newer one yourself, built for the
kotlinx-datetime your build resolves; Gradle takes the higher version:

```kotlin
dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-datetime-zoneinfo:$ianaRelease-spi.$kotlinxDatetimeVersion")
}
```

The table is built against kotlinx-datetime's internals, so after upgrading kotlinx-datetime, declare the
`kotlinx-datetime-zoneinfo` built for that version too. Gradle compares the IANA release first, so an older table for
a newer kotlinx-datetime loses to the one `time` brings.

The table takes about 1 MB. On Wasm/WASI, adding it also makes kotlinx-datetime's own `TimeZoneContext.System` answer
from it, for the whole program.

Each `timeZoneOf` call reads the zone from the table again, so look a zone up once and keep the `Zone`.

## A zone's answers

- `offsetAt(instant)`: the offset from UTC at that instant.
- `instant.toLocalDateTime(zone)`: the date and time a clock in the zone shows, a `Result` that is
  `ZoneLookupError.OutOfRange` only within a year of `Instant`'s own limits.
- `dateTime.toInstant(zone)`: the instant a clock in the zone shows that date and time. In a gap, such as the hour
  skipped when summer time starts, the offset before the gap applies, so `02:30` becomes `03:30`; in an overlap the
  earlier instant wins. kotlinx-datetime answers the same.
- An instant past the years `LocalDateTime` holds, about 1e9 either side of 1970, has the offset at that range's edge.

## License

[Apache-2.0](../LICENSE).
