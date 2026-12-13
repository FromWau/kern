# A time zone by name, alike on every target: research for todo 116 (2026-12-13)

kotlinx-datetime 0.8.0's `TimeZone.of("Europe/Vienna")` answers on the JVM and native and throws on JS, wasmJs and
wasmWasi. klap-datetime's `--zone` therefore works on some targets only, and klap-datetime stays off web until kern
closes the gap. This file holds the precedents, what each option answers per target (run on this machine where
possible), and the decisions left for the owner. Nothing in kern's source changed.

Machine: Linux x86_64, Node 26.15.0 (ICU 78.3, its tz data 2026a), Kotlin 2.4.21, kotlinx-datetime 0.8.0, JDK
27.0.1.1 (tzdb 2026e), system tzdata 2026f, Go 1.27.5. Probes ran in a scratch Gradle project (jvm, linuxX64, js,
wasmJs, wasmWasi, all on Node), every command under `timeout`; the project and clones are deleted.

Grounding labels: "2 sources, run here", "2 sources, not runnable here", "1 source, run here", "1 source".

## Precedents in kern

| precedent | where | what it settled | points to |
|---|---|---|---|
| A platform gap is kern's to close, in its own module | todo.md:186 (115-a), `number/build.gradle.kts`, `number/.../HexFloat.kt:19` | klap's hex float reader moved to a new `number` module: one implementation in common code, every target alike, no platform fallback | a module of its own (`time`), and porting logic into kern rather than accepting a per-target answer |
| Node gets the real thing, browser and WASI a typed `Unsupported` | spec `2026-12-12-fs-web-design.md:50` (W1), todo.md:227 | fs on Node through Node's own `fs`; browser and WASI answer `Unsupported`; a WASI port waits for a runner with preopens (todo 121) | host data on Node, `Unsupported` on WASI |
| Unsupported is a typed answer, never a throw | `env/.../WorkingDirectory.kt:20-31`, `WorkingDirectory.wasmWasi.kt:8`, `WorkingDirectory.web.kt:11` | `workingDirectory()` answers `Err(Unsupported)` on WASI and in a browser | option (c) as the answer where no data is reachable |
| Each Unsupported names its runtime and its fix | spec W4 (`:53`), `host/.../NativeUnavailable.kt:23-30` (`Browser`, `Wasi`) | owner, todo.md:234: "this feels like a bandaid instead of actually implementing a fix" | a real implementation where one is possible; an `Unsupported` only where none is, with a reason that says the fix |
| Node built-ins are reached through `process.getBuiltinModule`, and kern has no npm dependency | `fs/.../NodeModules.kt:17-21`, `dirs/.../BaseDirsFactory.web.kt:44-54`, `host/.../Node.kt:7`; `grep -rn 'npm(' --include=*.kts` over kern finds nothing | web code uses what Node ships | against bundling `@js-joda/timezone` from npm |
| kern computes the offset itself where kotlinx-datetime answers wrong | `logger/.../LocalClock.kt:13-21` (`fun interface LocalClock { offsetAt }`), `logger/.../LocalClock.posix.kt:17-31` | the logger reads the local offset through libc `localtime_r`, because kotlinx-datetime native ignores `TZ` | kern's own offset lookup behind a small interface is an existing shape |
| POSIX, C, Rust std and Go are the standard for open behaviour | memory "POSIX is the standard" | | a zone is the host's tz database (TZif files, tzfile(5)); Go on js/wasm reads them on Node, jiff bundles on wasm |

## What kotlinx-datetime 0.8.0 does per target, and why

| target | database | `TimeZone.of("Europe/Vienna")` | grounding |
|---|---|---|---|
| JVM | `java.time` (the JDK's tzdb, 2026e here) | works | 2 sources, run here |
| linuxX64 (native) | `/usr/share/zoneinfo` TZif files, parsed by kotlinx's own `Tzfile.kt` | works | 2 sources, run here |
| JS, wasmJs | whatever `ZoneRulesProvider.getTzdbData()` of the npm module `@js-joda/core` returns; that function exists only once `@js-joda/timezone` is loaded | throws `IllegalTimeZoneException: Invalid zone ID: Europe/Vienna` | 2 sources, run here |
| wasmWasi | a `TimeZonesProvider` registered through `initializeTimeZonesProvider`; none unless `kotlinx-datetime-zoneinfo` is on the classpath | throws the same | 2 sources, run here |

Sources: README v0.8.0 "Note about time zones in JS", "in Wasm/JS", "in Wasm/WASI"; the code at tag v0.8.0,
`core/commonJs/src/internal/Platform.kt` (`readTzdb`, `timeZoneById`), `core/js/src/PlatformSpecifics.kt`,
`core/wasmWasi/src/internal/TimeZonesInitializer.kt`; the baseline probe (every target, below). Upstream tracks it as
an open issue: Kotlin/kotlinx-datetime#324 "Choose the standard timezone database provider for JS and Wasm" (open;
last maintainer comment 2025-11-24: WASI's clock proposal could help but is not standardised).

Two facts that shape every option:

- **kern cannot build a kotlinx `TimeZone` from its own rules.** `TimeZone`'s constructor is internal
  (`core/commonKotlin/src/TimeZone.kt:17`, `public actual open class TimeZone internal constructor()`), and so is
  `RegionTimeZone`. Compiling `object Mine : kotlinx.datetime.TimeZone()` for linuxX64 fails: "Cannot access
  'constructor(): TimeZone': it is internal". 2 sources, run here. The only routes to a region `TimeZone` on web are
  kotlinx's own two data hooks: js-joda's `getTzdbData` on JS and wasmJs, `initializeTimeZonesProvider` on WASI.
- **On JS and wasmJs kotlinx extrapolates nothing.** `Platform.kt` builds each zone with `recurringZoneRules = null`,
  so past the last transition the data lists, the zone keeps its last offset forever. Read in the source, and seen in
  the probe with `@js-joda/timezone` 2.3.0 (below). 2 sources, run here.

## Options, and what each answers here

Probe cases: Europe/Vienna at 2026-01-15T12:00Z (winter), 2026-07-01T12:00Z (summer), 2050-07-01T12:00Z, 1850-01-01Z
(local mean time, +01:05:21 = 3921 s); a sweep of 9,500 instants from 1900 to 2100 (every 7 days 13 h) summed per
decade; `Mars/Base`; `europe/vienna`; `US/Pacific`; `+02:00`; `../../../etc/passwd`. The reference is the JVM's
`TimeZone.of`, which linuxX64 matched exactly.

Reference answer, JVM and linuxX64: winter 3600, summer 7200, 2050 7200, 1850 3921; sweep identical on both; Mars/Base,
europe/vienna and the traversal refused.

### (a) Bundle the database on web

**JS and wasmJs: npm `@js-joda/timezone` plus the README's init block.**

| version | tz data | 2026 winter/summer | 2050 summer | 1850 | sweep vs JVM | grounding |
|---|---|---|---|---|---|---|
| 2.3.0 (the version kotlinx's own tests use, `core/build.gradle.kts:204`) | 2020a | 3600 / 7200 | **3600** | **3600** | equal through the 2020s, then daylight time stops in the 2030s and never returns | 2 sources, run here |
| 3.2.1 (latest on npm) | 2026f | 3600 / 7200 | 7200 | 3921 | identical to 2100 | 2 sources, run here |

- Works from wasmJs as well as JS (README's wasmJs block; run here: same answers on both).
- 3.2.1 lists Vienna's transitions to 2499-10-25; from then on the offset freezes (computed from its packed data,
  run here; the freeze is the `recurringZoneRules = null` above).
- 3.2.1 declares the peer dependency `@js-joda/core >=5.7.0`, while kotlinx-datetime 0.8.0 pins `@js-joda/core`
  3.2.0 (`core/build.gradle.kts:198`). It installed and answered correctly here, but it is a combination neither
  project tests. 2 sources (npm metadata, kotlinx build file), run here.
- Size: `dist/js-joda-timezone.js` 743 KB (min 733 KB, 38 KB gzipped); the npm package unpacks to 5.2 MB. Every Node
  install of a kern program carries it; a browser bundle would carry the minified file. Licence BSD-3-Clause. Run here.
- An init block (`@JsModule("@js-joda/timezone") external object …` plus a reference) must be compiled into the
  program; kern would hold it in its web source sets.
- Unknown names, wrong case and the traversal are refused, as on the JVM. Run here.

**wasmWasi: `kotlinx-datetime-zoneinfo` 2026b-spi.0.8.0.**

- One dependency in `wasmWasiMain`; it registers itself (`@EagerInitialization` in
  `timezones/full/common/src/TimeZonesInitializer.kt`). The artifact exists for wasmWasi only
  (`kotlinx-datetime-zoneinfo-wasm-wasi`; its build file declares only `wasmWasi`). 2 sources, run here.
- Size: a minimal WASI program grows from 209 KB to 574 KB optimised (+365 KB; 916 KB to 1,306 KB unoptimised). The
  klib is 1.2 MB. Run here.
- **Its data is wrong after 2037.** 320 of the 597 zones it shares with the system carry a different TZif footer
  (the POSIX rule used after the last listed transition). Europe/Vienna's says `CET-1CEST,M3.5.0,M10.5.0`, the
  system's `CET-1CEST,M3.5.0,M10.5.0/3`: the autumn change lands an hour early, at 00:00Z instead of 01:00Z, every
  year from 2038. `zdump -v` on the two files shows the 2038 change at 00:00Z and 01:00Z. Run on WASI: Vienna
  2050-10-30T00:30Z answers 3600, the JVM 7200; Europe/Warsaw likewise; Pacific/Auckland and Pacific/Chatham keep
  daylight time into April 2050 (footer `M4.1.0/62` against the system's `M4.1.0/3`). 2 sources (the files and the
  WASI run), run here. No upstream issue found (`gh search issues` in Kotlin/kotlinx-datetime, five queries).
- **kern could feed its own TZif data instead.** `initializeTimeZonesProvider(provider)` is public but guarded by
  the internal `@InternalDateTimeApi`; `@OptIn` on it does not compile ("it is internal in file"), but
  `languageSettings.optIn("kotlinx.datetime.internal.InternalDateTimeApi")` does, as the zoneinfo module itself
  does. Fed the system's `/usr/share/zoneinfo/Europe/Vienna` bytes, WASI answered exactly the JVM's values and
  sweep, and refused the other names. Run here, 2 sources (the source file and the run). The cost: an internal API
  kotlinx may change in any release, and kern maintaining a database bundle per IANA release.

### (b) The host's data on Node

**Node's `Intl.DateTimeFormat(…, { timeZone, timeZoneName: 'longOffset' })`.**

- Answers the offset at an instant, seconds included (`GMT+01:05:21` for Vienna 1850). On JS and wasmJs: winter
  3600, summer 7200, 2050 7200, 1850 3921, sweep identical to the JVM's to 2100. Run here; the format is documented by
  MDN (`longOffset`, "GMT-08:00"); seconds: 1 source, run here.
- Unknown names throw `RangeError: Invalid time zone specified: Mars/Base`. Run here; MDN lists `RangeError` for
  invalid options. 2 sources, run here.
- **Names match case-insensitively**, unlike the JVM and native: `europe/vienna` resolves to `Europe/Vienna`.
  ECMA-402 §6.1 ("interpreted in an ASCII-case-insensitive manner") and run here. `resolvedOptions().timeZone` turns
  links into their zone (`US/Pacific` to `America/Los_Angeles`). Run here, 1 source.
- Offset names work (`+02:00`), as `TimeZone.of` takes them (MDN, run here).
- It is a transition-free answer: Intl gives the offset at an instant, nothing else. Local date-time to instant then
  follows kotlinx's documented rule (`common/src/TimeZone.kt:191-199`: in a gap the earlier offset, in an overlap the
  earlier instant), which kern can compute from two `offsetAt` lookups as kotlinx's own JS `SystemTimeZone` does.
- Cost: none in size. 117 µs per lookup when a formatter is built each time, 7 µs with one formatter kept per zone
  (run here, 20,000 calls). `Date` covers ±8.64e15 ms; past that Intl throws `RangeError` (run here).
- Availability: official Node binaries are built with full ICU (nodejs.org/api/intl.html: "The official binaries are
  also built in this mode"); a Node built `--with-intl=none` has no `Intl` object at all; what `small-icu` does with
  zones is not stated there and was not run. Every Node host, Windows included. Browsers have it too (ECMA-402, MDN;
  not runnable here: kern's browser test tasks are off). Node 26.15 ships tz 2026a, older than the system's 2026f.
- Gotcha for the implementation, run here: Kotlin/JS's `js("…")` parser reads `new Intl.DateTimeFormat(…).m()` as
  `new (Intl.DateTimeFormat(…).m)()` ("resolvedOptions is not a constructor"); `(new Intl.DateTimeFormat(…)).m()`
  works. wasmJs parsed it correctly. 1 source, run here.

**The system's `/usr/share/zoneinfo` read through Node's `fs`.**

- TZif is RFC 8536 (`file` reports "timezone data (fat), version 2"). A small reader (v2 header, 64-bit
  transitions, types, POSIX footer) answered exactly the JVM's values and sweep on JS, wasmJs and the JVM. Run here.
- kotlinx-datetime's own reader (`core/commonKotlin/src/internal/Tzfile.kt`, 397 lines, plus `TimeZoneRules.kt` and
  `MonthDayTime.kt`) is internal, so not callable; it is Apache 2.0, as kern is, so it could be ported with its notice.
- **A name is a path**: the naive probe read `/etc/passwd` for `../../../etc/passwd` (it failed only because the file
  is not TZif). kotlinx native refuses absolute names and `..` components (`TzdbOnFilesystem.kt`, `rulesForId`).
  Run here, 2 sources.
- Node on Windows has no such folder, and minimal containers often lack tzdata; Intl has neither gap.
- Cost: about 9 µs per file read (run here).

**WASI** sees no host file under Kotlin's Node runner (fs's W1 and todo 121), and has no `Intl`. Host data is not
reachable there.

**Feeding host data into kotlinx's TimeZone on JS (considered, not run).** kern could install its own
`getTzdbData` on `@js-joda/core`'s `ZoneRulesProvider`, built from TZif files or Intl, in moment-timezone's packed
format. Rejected: it leans on two internals (kotlinx reading `getTzdbData` once, and the packed format), it must run
before kotlinx first reads the database, kotlinx reads every zone at once, and without recurring rules each zone must
be expanded to explicit transitions for centuries.

### (c) A typed Unsupported

`Result<TimeZone, TimeZoneError>` over `TimeZone.of`, answering `Unsupported` on web. No size, no data, but it only
types the refusal klap-datetime already makes (`DateTimeConverters.kt:52-53`); `--zone Europe/Vienna` still works
on some targets only.

### What others do

| project | wasm in a JS host | WASI | elsewhere | grounding |
|---|---|---|---|---|
| Go (`time`) | `GOOS=js` reads `/usr/share/zoneinfo/` through Node's fs (`src/time/zoneinfo_js.go:14-18`); run here: Vienna 3600/7200/7200 from the host file, a trace shows `open /usr/share/zoneinfo//Europe/Vienna` | `platformZoneSources = []` (`zoneinfo_wasip1.go`): "Bad file number" unless the program imports `time/tzdata` | `time/tzdata` embeds the database, "about 450 KB" (its doc), +396 KB measured here; "should normally be imported by a program's main package, not by a library" | 2 sources, run here |
| jiff (Rust) | bundles the database on all wasm targets by default (`tzdb-bundle-platform`); its `js` feature uses Intl only for the system zone's name | bundled; reading the host's needs the sandbox relaxed | reads `/usr/share/zoneinfo` on Unix, bundles on Windows; `jiff-tzdb` is 207 KB of concatenated TZif; lookup ignores ASCII case | 2 sources (`PLATFORM.md`, `crates/jiff-tzdb`), not runnable here |
| chrono-tz (Rust) | compiles the whole IANA database into the binary on every target, with a regex filter to shrink it | same | same | 1 source (README) |

Go's doc states the same split kern faces: the library does not decide to carry the database; the program does.

## Scope

**What klap-datetime needs.** `datetime/.../DateTimeConverters.kt:52-92`: `.timeZone()` on an operand or option,
returning a kotlinx `TimeZone`, refusing as `DateTimeError.NotATimeZone`; accepts a region id, `UTC`, or an offset
(`+02:00`); its test (`DateTimeConvertersTest.kt:81-93`) also refuses `Europe/vienna ` and `+25:00`. A program then
uses the zone with kotlinx (`toLocalDateTime`, `toInstant`). Whether that stays a kotlinx `TimeZone` is decision T1.

**Settled here (not asked):**

- A new module `time` beside `number`, building every target kern builds, as 115-a did. It depends on
  kotlinx-datetime (logger already does).
- One public call in commonMain, `timeZoneOf(name: String): Result<…, TimeZoneError>` (two ways to fail, so a
  `Result`, not `OrNull`): `TimeZoneError.Unknown(name)` for a name the database lacks, and
  `TimeZoneError.Unsupported(why)` where no database is reachable, its `why` naming the runtime and the fix (W4).
- Names are matched in the IANA casing, as the JVM and native do. Where Intl answers, a name whose case differs from
  the zone Intl resolves is `Unknown`, so `europe/vienna` is refused on every target. A wrong-case link (`us/pacific`)
  would still pass on Node, since Intl resolves it to another name; documented as a known difference.
- A name is never used as a path without refusing absolute names and `..`, as kotlinx native does, if any TZif route
  is built.
- Each target answers from its own host's database (JDK, system files, Node's ICU), as POSIX and Go do; the versions
  differ (2026e, 2026f, 2026a here) and the docs say so. All three agreed on Europe/Vienna from 1850 to 2100 here.
- On Node, one `Intl.DateTimeFormat` per zone is kept (16 times faster), and instants outside `Date`'s range take
  the offset at its edge.

## Decisions for the owner

### T1: What `timeZoneOf("Europe/Vienna")` gives, and where web gets its data

Before: a program built for every kern target looks up a zone by name.

```kotlin
val zone = timeZoneOf("Europe/Vienna")
```

Run, on JVM, linuxX64, JS on Node, wasmJs on Node, WASI on Node, and in a browser:

```kotlin
zone.map { it.offsetAt(Instant.parse("2050-07-01T12:00:00Z")) }
```

- **A (Recommended): kern's own zone type, filled from each host's database: kotlinx's on the JVM and native, Node's
  `Intl` on JS and wasmJs, `Unsupported` on WASI.** Backed by fs W1 (spec `:50`: Node gets the real thing, WASI a
  typed `Unsupported`), kern's zero npm dependencies and Node built-ins only (`NodeModules.kt:17-21`), and the
  logger's own offset lookup (`LocalClock.kt:13-21`). No size cost, data current with each host, and browsers work
  too. klap-datetime's `.timeZone()` returns kern's type instead of kotlinx's; kern's type offers `offsetAt`,
  `Instant` to `LocalDateTime` and back with kotlinx's gap and overlap rule, all as kotlinx values. WASI is decided
  in T2.
  ```text
  JVM        Ok(+02:00)
  linuxX64   Ok(+02:00)
  JS (Node)  Ok(+02:00)          from Intl, run here
  wasmJs     Ok(+02:00)          from Intl, run here
  browser    Ok(+02:00)          from Intl, not run here
  WASI       Err(Unsupported(Wasi))   or Ok(+02:00) with T2 B
  ```
- **B: kotlinx's `TimeZone` everywhere, with bundled data on web:** npm `@js-joda/timezone` 3.2.1 on JS and wasmJs
  (the first npm dependency in kern; 743 KB in every Node install; a peer range kotlinx does not meet but which ran
  correctly), and on WASI kern's own TZif bundle registered through kotlinx's internal provider hook (not
  `kotlinx-datetime-zoneinfo` 2026b, whose rules after 2037 are wrong in 320 zones). klap-datetime is unchanged.
  kern owns a database bundle per IANA release and an internal kotlinx API that may move.
  ```text
  JVM        Ok(TimeZone Europe/Vienna) -> +02:00
  linuxX64   Ok(TimeZone Europe/Vienna) -> +02:00
  JS (Node)  Ok(TimeZone Europe/Vienna) -> +02:00   with js-joda 3.2.1, run here (2.3.0 answers +01:00)
  wasmJs     Ok(TimeZone Europe/Vienna) -> +02:00   same, run here
  browser    Ok(TimeZone Europe/Vienna) -> +02:00   not run here
  WASI       Ok(TimeZone Europe/Vienna) -> +02:00   kern-fed TZif, run here
  ```
- **C: kotlinx's `TimeZone` and a typed `Unsupported` on web.** Nothing bundled, nothing new; the gap stays, only
  typed. klap-datetime stays off web or refuses region zones there.
  ```text
  JVM        Ok(TimeZone Europe/Vienna) -> +02:00
  linuxX64   Ok(TimeZone Europe/Vienna) -> +02:00
  JS (Node)  Err(Unsupported(Web))
  wasmJs     Err(Unsupported(Web))
  browser    Err(Unsupported(Web))
  WASI       Err(Unsupported(Wasi))
  ```

### T2: A region zone on WASI (asked only if T1 is A)

Before: a program built for wasmWasi and run by Kotlin's Node runner, which hands it no folder and no `Intl`.

```kotlin
val zone = timeZoneOf("Europe/Vienna")
```

Run:

```kotlin
zone.map { it.offsetAt(Instant.parse("2050-07-01T12:00:00Z")) }
```

- **A (Recommended): a typed `Unsupported` naming WASI and its fix (build for JS or wasmJs and run on Node).**
  Backed by fs W1 (spec `:50`) and `env.workingDirectory()` on WASI (`WorkingDirectory.wasmWasi.kt:8`); a later
  WASI port with preopens (todo 121) could read the host's TZif files then. `UTC` and offset names (`+02:00`) still
  work.
  ```text
  Err(TimeZoneError.Unsupported(why = Wasi))
  ```
- **B: kern bundles the IANA database for WASI only** (a TZif reader ported from kotlinx-datetime, Apache 2.0, and
  the data, about 200 to 400 KB in every WASI program; jiff's bundle is 207 KB, Go's +396 KB). Every target then
  answers; kern updates the bundle with each IANA release, and WASI may answer an older database than the host's.
  ```text
  Ok(+02:00)
  ```

## Could not verify

- `Intl` time zones in a browser: no browser test task in kern; MDN and ECMA-402 only.
- `Intl` time zones on a Node built with `small-icu` or `system-icu`: Node's docs do not say; not run.
- Node on macOS and Windows: not run (the code would be the same `Intl` call; CI's web job per W3 would cover it).
- No upstream issue about `kotlinx-datetime-zoneinfo` 2026b's footers was found; the cause in its generator
  (`@tubular/time-tzdb -b --large`) was not traced.
